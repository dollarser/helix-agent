package com.hilex.app.eval

internal fun matchesWarehouseReport(
    text: String,
    expected: Map<String, Int>,
): Boolean {
    val rows =
        text
            .removePrefix("\uFEFF")
            .trimEnd('\n', '\r')
            .lines()
            .map { it.split('\t') }
    if (rows.first() != listOf("slip", "shortfall") || rows.size != expected.size + 1) return false
    val remaining = expected.toMutableMap()
    return rows.drop(1).all { row ->
        row.size == 2 && row[0] in remaining && row[1].toIntOrNull() == remaining.remove(row[0])
    }
}

internal enum class IncreaseGrade { CORRECT, INCORRECT, REVIEW }

// Recognize whole, unambiguous answers. Leave other natural language for transcript review.
internal fun gradeIncrease(
    text: String,
    a: Int,
    b: Int,
): IncreaseGrade {
    val answer =
        text
            .trim()
            .replace("**", "")
            .replace("`", "")
            .trimEnd('.', '。')
            .trim()
    val amount = "([+-]?\\d+)"
    val prefix = "(?:(?:the )?increase(?: in B over A| from A to B)?(?: is| of)?|B (?:increased by|exceeds A by))"
    val claim = Regex("(?:$prefix\\s*:?\\s*)?$amount(?: units?)?", RegexOption.IGNORE_CASE)
    val equation = Regex("$b\\s*[-−]\\s*$a\\s*=\\s*$amount(?: units?)?", RegexOption.IGNORE_CASE)
    val match = claim.matchEntire(answer) ?: equation.matchEntire(answer) ?: return IncreaseGrade.REVIEW
    return if (match.groupValues[1].toIntOrNull() == b - a) IncreaseGrade.CORRECT else IncreaseGrade.INCORRECT
}
