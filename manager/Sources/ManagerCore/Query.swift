import Foundation

/// `device:"Galaxy S25",Pixel` or `-tag:old`. Values in one token are alternatives.
public struct Token: Hashable, Codable, Sendable {
    public var key: Key
    public var values: [String]
    public var negated: Bool

    public init(_ key: Key, _ values: [String], negated: Bool = false) {
        self.key = key
        self.values = values
        self.negated = negated
    }

    public var raw: String {
        let list = values.map { v in
            v.contains(where: { $0.isWhitespace || $0 == "," || $0 == "\"" })
                ? "\"" + v.replacingOccurrences(of: "\"", with: "") + "\"" : v
        }
        return (negated ? "-" : "") + key.rawValue + ":" + list.joined(separator: ",")
    }
}

/// A search: tokens plus free words. The filter menus, the search field and saved filters all edit this one value.
///
/// Different keys must all match. Several tokens of one key widen the result, because an instance has one app or one
/// proxy; tags are the exception, since an instance can have many: `tag:a tag:b` needs both, `tag:a,b` either.
public struct Query: Hashable, Codable, Sendable {
    public var tokens: [Token]
    public var text: String

    public init(tokens: [Token] = [], text: String = "") {
        self.tokens = tokens
        self.text = text
    }

    public init(_ raw: String) {
        self.init()
        var words: [String] = []
        for word in Lexer.words(raw) {
            if let token = Lexer.token(word) {
                if !token.values.isEmpty { tokens.append(token) }
            } else {
                words.append(word.raw)
            }
        }
        text = words.joined(separator: " ")
    }

    public var raw: String { (tokens.map(\.raw) + (text.isEmpty ? [] : [text])).joined(separator: " ") }
    public var isEmpty: Bool { tokens.isEmpty && text.allSatisfy(\.isWhitespace) }

    /// This query and what is still being typed.
    public func adding(_ typed: String) -> Query {
        let more = Query(typed)
        return Query(tokens: tokens + more.tokens, text: [text, more.text].filter { !$0.isEmpty }.joined(separator: " "))
    }

    public func contains(_ key: Key, _ value: String) -> Bool {
        tokens.contains { $0.key == key && !$0.negated && $0.values.contains(value) }
    }

    /// Adds or removes one value, as a filter menu does: values of a key share a token.
    public mutating func toggle(_ key: Key, _ value: String) {
        if contains(key, value) {
            for i in tokens.indices where tokens[i].key == key && !tokens[i].negated {
                tokens[i].values.removeAll { $0 == value }
            }
            tokens.removeAll { $0.values.isEmpty }
        } else if let i = tokens.firstIndex(where: { $0.key == key && !$0.negated }) {
            tokens[i].values.append(value)
        } else {
            tokens.append(Token(key, [value]))
        }
    }
}

enum Lexer {
    struct Word {
        var raw = ""
        /// Text split at unquoted commas, quotes removed.
        var parts = [""]
        /// Offset in `parts[0]` of the first unquoted colon.
        var colon: Int?
        var openQuote = false
    }

    static func words(_ raw: String) -> [Word] {
        var out: [Word] = [], word = Word(), quoted = false
        for c in raw {
            if c.isWhitespace && !quoted {
                if !word.raw.isEmpty { out.append(word) }
                word = Word()
                continue
            }
            word.raw.append(c)
            if c == "\"" {
                quoted.toggle()
            } else if c == "," && !quoted && word.colon != nil {
                word.parts.append("")
            } else {
                if c == ":" && !quoted && word.colon == nil { word.colon = word.parts[0].count }
                word.parts[word.parts.count - 1].append(c)
            }
        }
        word.openQuote = quoted
        if !word.raw.isEmpty { out.append(word) }
        return out
    }

    /// A word that starts with a known key. `values` is empty while only `app:` has been typed.
    static func token(_ word: Word) -> Token? {
        guard let colon = word.colon else { return nil }
        var name = String(word.parts[0].prefix(colon))
        let negated = name.hasPrefix("-")
        if negated { name.removeFirst() }
        guard let key = Key(rawValue: name.lowercased()) else { return nil }
        var values = word.parts
        values[0] = String(values[0].dropFirst(colon + 1))
        return Token(key, values.filter { !$0.isEmpty }, negated: negated)
    }
}
