package com.example.util

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * محرك حسابات Kotlin خالص يعتمد كليًا على BigDecimal بدون استخدام Double.
 * يدعم:
 * - دقة عشرية تامة (0.1 + 0.2 = 0.3)
 * - أولوية العمليات الحسابية (× و ÷ قبل + و -)
 * - إزالة الأصفار العشرية الزائدة
 * - حد أقصى 15 رقمًا للمدخلات والدقة الحسابية
 * - القسمة على صفر تعطي "غير معرّف" بدون انهيار
 * - النسبة المئوية (%) كما في الآلات الحاسبة القياسية (50 + 10% = 55، 200 - 15% = 170، 200 × 10% = 20)
 * - تغيير الإشارة (±)، مسح الكل (C)، والتراجع (⌫)
 * - أرقام إنجليزية (0-9) دائمًا
 */
class CalculatorEngine(initialState: String? = null) {

    companion object {
        const val MAX_DIGITS = 15
        const val ERROR_UNDEFINED = "غير معرّف"
        private val MATH_CONTEXT = MathContext(MAX_DIGITS, RoundingMode.HALF_UP)
        private val HUNDRED = BigDecimal("100")

        fun normalizeDigitsToEnglish(input: String): String {
            val sb = StringBuilder(input.length)
            for (ch in input) {
                when (ch) {
                    in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                    in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                    '−', '–' -> sb.append('-')
                    '*' -> sb.append('×')
                    '/' -> sb.append('÷')
                    '٫', ',' -> sb.append('.')
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

        fun formatBigDecimal(value: BigDecimal): String {
            if (value.compareTo(BigDecimal.ZERO) == 0) return "0"
            val rounded = value.round(MATH_CONTEXT).stripTrailingZeros()
            if (rounded.compareTo(BigDecimal.ZERO) == 0) return "0"
            return rounded.toPlainString()
        }
    }

    private val tokens = mutableListOf<String>()
    private var currentInput: String = "0"
    private var justEvaluated: Boolean = false
    private var isError: Boolean = false

    init {
        if (!initialState.isNullOrBlank()) {
            restoreState(initialState)
        }
    }

    val displayValue: String
        get() = when {
            isError -> ERROR_UNDEFINED
            currentInput.isNotEmpty() -> currentInput
            tokens.isNotEmpty() -> {
                val lastNumber = tokens.lastOrNull { it != "+" && it != "-" && it != "×" && it != "÷" }
                lastNumber ?: "0"
            }
            else -> "0"
        }

    val expressionPreview: String
        get() {
            if (isError) return ""
            if (tokens.isEmpty()) return ""
            val base = tokens.joinToString(" ")
            return if (currentInput.isNotEmpty()) "$base $currentInput" else base
        }

    fun inputDigit(digitChar: Char) {
        val normalized = normalizeDigitsToEnglish(digitChar.toString()).firstOrNull() ?: return
        if (normalized !in '0'..'9') return

        if (isError) {
            clear()
        }
        if (justEvaluated) {
            tokens.clear()
            currentInput = normalized.toString()
            justEvaluated = false
            return
        }

        if (currentInput.isEmpty() || currentInput == "0") {
            currentInput = normalized.toString()
            return
        }
        if (currentInput == "-0") {
            currentInput = if (normalized == '0') "-0" else "-$normalized"
            return
        }

        if (countDigits(currentInput) >= MAX_DIGITS) {
            return
        }
        currentInput += normalized
    }

    fun inputDecimal() {
        if (isError) {
            clear()
        }
        if (justEvaluated) {
            tokens.clear()
            currentInput = "0."
            justEvaluated = false
            return
        }
        if (currentInput.isEmpty()) {
            currentInput = "0."
            return
        }
        if (currentInput.contains('.')) {
            return
        }
        if (countDigits(currentInput) >= MAX_DIGITS) {
            return
        }
        currentInput += "."
    }

    fun inputOperator(rawOp: String) {
        if (isError) return
        val op = when (rawOp.trim()) {
            "+" -> "+"
            "-", "−" -> "-"
            "×", "*", "x", "X" -> "×"
            "÷", "/" -> "÷"
            else -> return
        }

        if (justEvaluated) {
            justEvaluated = false
        }

        if (currentInput.isNotEmpty() && currentInput != "-") {
            val cleaned = sanitizeOperandString(currentInput)
            tokens.add(cleaned)
            tokens.add(op)
            currentInput = ""
        } else if (tokens.isNotEmpty() && isOperator(tokens.last())) {
            tokens[tokens.lastIndex] = op
        } else if (tokens.isEmpty()) {
            tokens.add("0")
            tokens.add(op)
            currentInput = ""
        }
    }

    fun toggleSign() {
        if (isError) return
        if (currentInput.isEmpty()) {
            if (tokens.isEmpty()) {
                currentInput = "0"
            }
            return
        }
        val bd = currentInput.toBigDecimalOrNull() ?: return
        if (bd.compareTo(BigDecimal.ZERO) == 0) {
            currentInput = if (currentInput.startsWith("-")) currentInput.removePrefix("-") else "0"
            return
        }
        currentInput = if (currentInput.startsWith("-")) {
            currentInput.removePrefix("-")
        } else {
            "-$currentInput"
        }
    }

    fun inputPercent() {
        if (isError) return
        if (currentInput.isEmpty()) return
        val currentBd = currentInput.toBigDecimalOrNull() ?: return

        val percentBd = if (tokens.size >= 2 && (tokens.last() == "+" || tokens.last() == "-")) {
            val baseResult = evaluateTokensList(tokens.dropLast(1))
            if (baseResult == null) {
                isError = true
                currentInput = ERROR_UNDEFINED
                tokens.clear()
                return
            }
            baseResult.multiply(currentBd, MATH_CONTEXT).divide(HUNDRED, MAX_DIGITS, RoundingMode.HALF_UP)
        } else {
            currentBd.divide(HUNDRED, MAX_DIGITS, RoundingMode.HALF_UP)
        }

        currentInput = formatBigDecimal(percentBd)
        justEvaluated = false
    }

    fun backspace() {
        if (isError) {
            clear()
            return
        }
        if (justEvaluated) {
            justEvaluated = false
        }
        if (currentInput.isNotEmpty()) {
            val next = currentInput.dropLast(1)
            currentInput = if (next.isEmpty() || next == "-" || next == "-0") {
                if (tokens.isEmpty()) "0" else ""
            } else {
                next
            }
        } else if (tokens.size >= 2 && isOperator(tokens.last())) {
            tokens.removeAt(tokens.lastIndex)
            currentInput = tokens.removeAt(tokens.lastIndex)
        }
    }

    fun clear() {
        tokens.clear()
        currentInput = "0"
        justEvaluated = false
        isError = false
    }

    fun evaluate(): String {
        if (isError) return ERROR_UNDEFINED

        val evalTokens = mutableListOf<String>()
        evalTokens.addAll(tokens)

        if (currentInput.isNotEmpty() && currentInput != "-") {
            evalTokens.add(sanitizeOperandString(currentInput))
        } else if (evalTokens.isNotEmpty() && isOperator(evalTokens.last())) {
            evalTokens.removeAt(evalTokens.lastIndex)
        }

        if (evalTokens.isEmpty()) {
            currentInput = "0"
            justEvaluated = true
            return "0"
        }

        val result = evaluateTokensList(evalTokens)
        if (result == null) {
            isError = true
            currentInput = ERROR_UNDEFINED
            tokens.clear()
            justEvaluated = true
            return ERROR_UNDEFINED
        }

        val formatted = formatBigDecimal(result)
        tokens.clear()
        currentInput = formatted
        justEvaluated = true
        isError = false
        return formatted
    }

    /**
     * يتيح تمرير سلسلة مفاتيح متتابعة أو تعبير كامل للاختبار المباشر (مثل "50 + 10% =").
     */
    fun pressSequence(sequence: String): String {
        val normalized = normalizeDigitsToEnglish(sequence)
        for (ch in normalized) {
            when (ch) {
                in '0'..'9' -> inputDigit(ch)
                '.' -> inputDecimal()
                '+', '-', '×', '÷' -> inputOperator(ch.toString())
                '%' -> inputPercent()
                '±' -> toggleSign()
                '⌫' -> backspace()
                'C', 'c' -> clear()
                '=' -> evaluate()
                ' ' -> Unit
            }
        }
        return displayValue
    }

    fun saveState(): String {
        return listOf(
            tokens.joinToString("|"),
            currentInput,
            justEvaluated.toString(),
            isError.toString()
        ).joinToString(";;")
    }

    fun restoreState(serialized: String) {
        val parts = serialized.split(";;")
        if (parts.size != 4) return
        tokens.clear()
        if (parts[0].isNotEmpty()) {
            tokens.addAll(parts[0].split("|"))
        }
        currentInput = parts[1]
        justEvaluated = parts[2].toBoolean()
        isError = parts[3].toBoolean()
    }

    private fun evaluateTokensList(exprTokens: List<String>): BigDecimal? {
        if (exprTokens.isEmpty()) return BigDecimal.ZERO

        // المرحلة الأولى: الضرب (×) والقسمة (÷) من اليسار إلى اليمين
        val pass1 = mutableListOf<String>()
        var i = 0
        while (i < exprTokens.size) {
            val token = exprTokens[i]
            if ((token == "×" || token == "÷") && pass1.isNotEmpty() && i + 1 < exprTokens.size) {
                val left = pass1.removeAt(pass1.lastIndex).toBigDecimalOrNull() ?: return null
                val right = exprTokens[i + 1].toBigDecimalOrNull() ?: return null
                val computed = if (token == "×") {
                    left.multiply(right, MATH_CONTEXT)
                } else {
                    if (right.compareTo(BigDecimal.ZERO) == 0) {
                        return null // قسمة على صفر
                    }
                    left.divide(right, MAX_DIGITS, RoundingMode.HALF_UP)
                }
                pass1.add(computed.toPlainString())
                i += 2
            } else {
                pass1.add(token)
                i++
            }
        }

        // المرحلة الثانية: الجمع (+) والطرح (-) من اليسار إلى اليمين
        var accumulator = pass1.firstOrNull()?.toBigDecimalOrNull() ?: return null
        var j = 1
        while (j + 1 < pass1.size) {
            val op = pass1[j]
            val right = pass1[j + 1].toBigDecimalOrNull() ?: return null
            accumulator = when (op) {
                "+" -> accumulator.add(right, MATH_CONTEXT)
                "-" -> accumulator.subtract(right, MATH_CONTEXT)
                else -> accumulator
            }
            j += 2
        }

        return accumulator
    }

    private fun sanitizeOperandString(raw: String): String {
        val bd = raw.toBigDecimalOrNull() ?: return "0"
        return formatBigDecimal(bd)
    }

    private fun countDigits(str: String): Int = str.count { it in '0'..'9' }

    private fun isOperator(token: String): Boolean =
        token == "+" || token == "-" || token == "×" || token == "÷"
}
