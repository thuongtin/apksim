/// How wide the grid's cards are: as many as fit at their smallest, and what is left shared out, so that no gap is left at
/// the end of a line.
public struct CardGrid: Equatable, Sendable {
    public var columns: Int
    public var width: Double

    public init(across: Double, smallest: Double, spacing: Double) {
        columns = max(Int((across + spacing) / (smallest + spacing)), 1)
        // Whole points: a sum a hair over the line's width moves its last card to the next line.
        width = max(((across - spacing * Double(columns - 1)) / Double(columns)).rounded(.down), 1)
    }
}
