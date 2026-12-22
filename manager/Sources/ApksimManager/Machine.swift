import Darwin
import Foundation

enum Memory {
    static let totalMB = Int(ProcessInfo.processInfo.physicalMemory / 1_048_576)

    /// What can be used without taking it from something running: all but app, wired and compressed memory, the way
    /// Activity Monitor counts what is used.
    static var availableMB: Int {
        var info = vm_statistics64(), size = mach_msg_type_number_t(MemoryLayout<vm_statistics64>.size / MemoryLayout<integer_t>.size)
        let host = mach_host_self()
        defer { mach_port_deallocate(mach_task_self_, host) }
        let ok = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(size)) { host_statistics64(host, HOST_VM_INFO64, $0, &size) }
        }
        guard ok == KERN_SUCCESS else { return 0 }
        let used = Int(info.internal_page_count) - Int(info.purgeable_count) + Int(info.wire_count) + Int(info.compressor_page_count)
        return totalMB - used * Int(getpagesize()) / 1_048_576
    }
}

enum Files {
    /// What a folder takes on the disk, in MB. Links are not followed.
    static func size(_ folder: String) -> Double {
        let keys: [URLResourceKey] = [.totalFileAllocatedSizeKey]
        guard let all = FileManager.default.enumerator(at: URL(filePath: folder), includingPropertiesForKeys: keys) else { return 0 }
        var bytes = 0
        for case let file as URL in all { bytes += (try? file.resourceValues(forKeys: Set(keys)))?.totalFileAllocatedSize ?? 0 }
        return Double(bytes) / 1_048_576
    }

    /// The last `most` bytes of a log, from a whole line on.
    static func tail(_ path: String, most: UInt64 = 200_000) -> String {
        guard let file = FileHandle(forReadingAtPath: path) else { return "" }
        defer { try? file.close() }
        let end = (try? file.seekToEnd()) ?? 0
        try? file.seek(toOffset: end > most ? end - most : 0)
        let text = String(decoding: (try? file.readToEnd()) ?? Data(), as: UTF8.self)
        return end > most ? text.split(separator: "\n", maxSplits: 1).last.map(String.init) ?? text : text
    }
}
