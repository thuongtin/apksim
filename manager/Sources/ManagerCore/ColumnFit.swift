/// Shares a list's width out among its columns, so that none is cut off at its edge while others have room to spare.
///
/// As many columns as can be whole are, from the first one: they give up what they have over their smallest width for it.
/// What is left over goes to those, first up to what they want, then up to their largest. The others follow at the width
/// they want, a scroll away. A width the user gave a column is not changed.
public enum ColumnFit {
    public struct Column {
        var min: Double, ideal: Double, max: Double, own: Double?

        public init(min: Double, ideal: Double, max: Double, own: Double? = nil) {
            (self.min, self.ideal, self.max, self.own) = (min, Swift.min(Swift.max(ideal, min), max), max, own)
        }
    }

    /// `room` is the width for the columns and the `spacing` that follows each.
    public static func widths(_ columns: [Column], spacing: Double, room: Double) -> [Double] {
        var widths = columns.map { $0.own ?? $0.min }, whole = 0, taken = 0.0
        while whole < columns.count, taken + widths[whole] + spacing <= room {
            taken += widths[whole] + spacing
            whole += 1
        }
        var left = room - taken
        // Not even the first fits, or a width the user gave fills the list: nothing to share.
        for limit in [\Column.ideal, \Column.max] {
            let wants = columns.indices.map { $0 < whole && columns[$0].own == nil ? columns[$0][keyPath: limit] - widths[$0] : 0 }
            let all = wants.reduce(0, +)
            guard all > 0, left > 0 else { continue }
            let share = Swift.min(left / all, 1)
            for n in columns.indices {
                // Whole points: a column between two pixels draws its texts blurred.
                let more = (wants[n] * share).rounded(.down)
                widths[n] += more
                left -= more
            }
        }
        // What the rounding left, so that the last one ends at the edge.
        if let first = columns.indices.first(where: { $0 < whole && columns[$0].own == nil && widths[$0] + left <= columns[$0].max }), left > 0 {
            widths[first] += left.rounded(.down)
        }
        for n in whole..<columns.count where columns[n].own == nil { widths[n] = columns[n].ideal }
        return widths
    }
}
