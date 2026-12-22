import Foundation

/// One line under the search field.
public struct Suggestion: Identifiable, Hashable, Sendable {
    public enum Action: Hashable, Sendable {
        case key(Key, negated: Bool)
        case value(Key, Choice, negated: Bool)
    }

    public var action: Action
    public var count: Int?

    public var id: String {
        switch action {
        case .key(let key, _): "key:" + key.rawValue
        case .value(let key, let choice, _): key.rawValue + ":" + choice.id
        }
    }

    public var title: String {
        switch action {
        case .key(let key, let negated): (negated ? "-" : "") + key.rawValue + ":"
        case .value(_, let choice, _): choice.title
        }
    }

    public var detail: String {
        switch action {
        case .key(let key, _): key.title
        case .value(let key, _, _): key.title
        }
    }

    public var symbol: String {
        switch action {
        case .key(let key, _): key.symbol
        case .value(_, let choice, _): choice.symbol
        }
    }
}

public enum Completion {
    /// The choices that match what was typed: that very title or alias, titles that start with it, then a word that starts with it, then an
    /// alias, then anywhere in the title. The given order holds within each group.
    public static func rank(_ choices: [Choice], _ typed: String, limit: Int = .max) -> [Choice] {
        let wanted = typed.folded.trimmingCharacters(in: .whitespaces)
        guard !wanted.isEmpty else { return Array(choices.prefix(limit)) }
        var groups: [[Choice]] = [[], [], [], [], []]
        for choice in choices {
            if choice.folded == wanted || choice.aliases == [wanted] {
                groups[0].append(choice)
            } else if choice.folded.hasPrefix(wanted) {
                groups[1].append(choice)
            } else if choice.folded.contains(" " + wanted) {
                groups[2].append(choice)
            } else if choice.aliases.contains(where: { $0.hasPrefix(wanted) }) {
                groups[3].append(choice)
            } else if choice.folded.contains(wanted) {
                groups[4].append(choice)
            }
        }
        return Array(groups.joined().prefix(limit))
    }

    /// Suggestions for the last word typed. Nothing typed: the keys. `app:` or `app:sh`: that key's values. Any other
    /// word: keys that start with it, then the values of every key.
    public static func suggest(_ typed: String, query: Query, catalog: Catalog, counts: [Key: [String: Int]] = [:],
                               limit: Int = 9) -> [Suggestion] {
        guard let word = lastWord(typed) else {
            return Key.allCases.map { Suggestion(action: .key($0, negated: false)) }
        }
        if let token = Lexer.token(word) {
            // A trailing comma asks for another value; otherwise the last one is still being typed.
            let partial = word.parts.count > 1 || !token.values.isEmpty ? lastPart(word) : ""
            let done = Set(token.values.dropLast(partial.isEmpty ? 0 : 1).map(\.folded))
            let open = (catalog.choices[token.key] ?? []).filter {
                !done.contains($0.value.folded) && !query.contains(token.key, $0.value)
            }
            return best(open, partial, counts[token.key], limit: limit).map {
                Suggestion(action: .value(token.key, $0, negated: token.negated), count: counts[token.key]?[$0.id])
            }
        }
        let negated = word.raw.hasPrefix("-")
        let partial = negated ? String(word.raw.dropFirst()) : word.raw
        let typedKeys = Key.allCases.filter { $0.rawValue.hasPrefix(partial.folded) }
        let keys = typedKeys + Key.allCases.filter { !typedKeys.contains($0) && $0.title.folded.hasPrefix(partial.folded) }
        var out = keys.map { Suggestion(action: .key($0, negated: negated)) }
        guard !partial.isEmpty else { return out }
        for key in Key.allCases {
            out += best(catalog.choices[key] ?? [], partial, counts[key], limit: 3)
                .filter { !query.contains(key, $0.value) }
                .map { Suggestion(action: .value(key, $0, negated: negated), count: counts[key]?[$0.id]) }
        }
        return Array(out.prefix(limit))
    }

    /// The query and the text left in the field after a suggestion is accepted.
    public static func accept(_ suggestion: Suggestion, typed: String, query: Query) -> (query: Query, typed: String) {
        let word = lastWord(typed)
        let before = String(typed.dropLast(word?.raw.count ?? 0))
        switch suggestion.action {
        case .key(let key, let negated):
            return (query, before + (negated ? "-" : "") + key.rawValue + ":")
        case .value(let key, let choice, let negated):
            var values: [String] = []
            if let word, let token = Lexer.token(word) {
                values = Array(token.values.dropLast(lastPart(word).isEmpty ? 0 : 1))
            }
            let kept = query.adding(before)
            var next = Query(tokens: kept.tokens, text: query.text)
            next.tokens.append(Token(key, values + [choice.value], negated: negated))
            return (next, Query(before).text.isEmpty ? "" : Query(before).text + " ")
        }
    }

    /// Ranked, the busiest first within each group, and what would show nothing after everything else.
    private static func best(_ choices: [Choice], _ typed: String, _ counts: [String: Int]?, limit: Int) -> [Choice] {
        let ranked = rank(byCount(choices, counts), typed)
        guard let counts else { return Array(ranked.prefix(limit)) }
        return Array((ranked.filter { counts[$0.id] ?? 0 > 0 } + ranked.filter { counts[$0.id] ?? 0 == 0 }).prefix(limit))
    }

    private static func byCount(_ choices: [Choice], _ counts: [String: Int]?) -> [Choice] {
        guard let counts else { return choices }
        return choices.enumerated().sorted {
            let a = counts[$0.element.id] ?? 0, b = counts[$1.element.id] ?? 0
            return a == b ? $0.offset < $1.offset : a > b
        }.map(\.element)
    }

    private static func lastWord(_ typed: String) -> Lexer.Word? {
        guard let word = Lexer.words(typed).last else { return nil }
        return typed.last!.isWhitespace && !word.openQuote ? nil : word
    }

    private static func lastPart(_ word: Lexer.Word) -> String {
        let part = word.parts.last!
        return word.parts.count == 1 ? String(part.dropFirst((word.colon ?? -1) + 1)) : part
    }
}
