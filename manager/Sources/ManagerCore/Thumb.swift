import Foundation

/// A running app's screen made small, as `thumb MAXPX [HASH]` on its control port answers it (Thumbnail.java). It lives
/// in memory only.
public struct Thumb: Equatable, Sendable {
    public let width: Int, height: Int
    /// Sent back with the next question, so that an unchanged screen is not sent again.
    public let hash: String
    /// BGRA, a line after another.
    public let pixels: Data

    public enum Answer: Equatable, Sendable {
        case new(Thumb)
        /// Nothing new to show: the same screen, none yet, or no answer this time.
        case same
        /// There is no picture to show of it now (a secure window, no frame yet): the last one is not to stay up.
        case withheld
        /// An instance started by an apksim without the command, which would answer the next question the same way.
        case unsupported
    }

    /// The line stays bytes: the picture is a couple of megabytes of it every second, and reading that as a `String`
    /// cost the manager several percent of a core. Only the few words before it are read as text.
    public static func parse(_ line: Data) -> Answer {
        let head = String(decoding: line.prefix(128), as: UTF8.self)
        if head.contains("unknown command") { return .unsupported }
        if line == Data("none".utf8) { return .withheld }
        let words = head.split(separator: " ", maxSplits: 4)
        guard words.count == 5, words[0] == "thumb", let width = Int(words[1]), let height = Int(words[2]),
              width > 0, height > 0, width <= 4096, height <= 4096 else { return .same }
        let start = words[..<4].reduce(0) { $0 + $1.utf8.count + 1 }
        guard let pixels = Data(base64Encoded: line.dropFirst(start)), pixels.count == width * height * 4 else { return .same }
        return .new(Thumb(width: width, height: height, hash: String(words[3]), pixels: pixels))
    }

    /// Asks the instance that listens on `port` of this Mac. Blocks for up to two seconds, so not on the main actor.
    public static func fetch(port: Int, max: Int, shown: String?) -> Answer {
        let request = "thumb \(max)" + (shown.map { " \($0)" } ?? "") + "\n"
        guard let port = UInt16(exactly: port), let line = ask(port, request) else { return .same }
        return parse(line)
    }

    /// One command on a connection of its own, and its line.
    private static func ask(_ port: UInt16, _ request: String) -> Data? {
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { return nil }
        defer { close(fd) }
        var wait = timeval(tv_sec: 2, tv_usec: 0), on: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &wait, socklen_t(MemoryLayout<timeval>.size))
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &wait, socklen_t(MemoryLayout<timeval>.size))
        // An instance that ends mid-question must not end the manager with a signal.
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &on, socklen_t(MemoryLayout<Int32>.size))
        var address = sockaddr_in()
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = port.bigEndian
        address.sin_addr.s_addr = inet_addr("127.0.0.1")
        let size = socklen_t(MemoryLayout<sockaddr_in>.size)
        let connected = withUnsafePointer(to: &address) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { connect(fd, $0, size) } }
        guard connected == 0 else { return nil }
        let bytes = Array(request.utf8)
        guard send(fd, bytes, bytes.count, 0) == bytes.count else { return nil }
        var answer = Data()
        var chunk = [UInt8](repeating: 0, count: 1 << 16)
        // The largest answer, a screen of 900 pixels a side in base64, is under 5 MB.
        while answer.count < 1 << 23 {
            let n = recv(fd, &chunk, chunk.count, 0)
            guard n > 0 else { return nil }
            if let end = chunk[0..<n].firstIndex(of: UInt8(ascii: "\n")) {
                answer.append(contentsOf: chunk[0..<end])
                return answer
            }
            answer.append(contentsOf: chunk[0..<n])
        }
        return nil
    }
}
