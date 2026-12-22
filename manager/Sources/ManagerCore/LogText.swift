import Foundation

/// An instance's log as people read it.
public enum LogText {
    /// The end of `text`, at most `most` characters from a whole line on (or the end of a last line longer than that), without the lines that come from the manager
    /// itself: it asks each open instance for its memory every few seconds, and apksim logs every command it is sent.
    public static func end(of text: String, most: Int) -> String {
        var lines = text.split(whereSeparator: \.isNewline)[...]
        lines = lines.filter { !($0.hasPrefix("[apksim] control ") && $0.hasSuffix(" stats")) }[...]
        var size = 0, from = lines.endIndex
        while from > lines.startIndex, size + lines[from - 1].count < most {
            from -= 1
            size += lines[from].count + 1
        }
        if from == lines.endIndex, let last = lines.last { return String(last.suffix(most)) }
        return lines[from...].joined(separator: "\n")
    }
}
