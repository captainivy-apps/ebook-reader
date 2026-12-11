package com.captainivy.ebookreader.data.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MathSyntaxTest {

    @Test
    fun `extracts inline and display formulas`() {
        val source = "行内 \$E=mc^2\$ 与独立公式：\n\n\$\$\na^2+b^2=c^2\n\$\$"
        val embedded = MathSyntax.embedMarkdown(source)
        val formulas = MathSyntax.formulasIn(embedded)

        assertEquals(2, formulas.size)
        assertEquals("E=mc^2", formulas[0].latex)
        assertFalse(formulas[0].display)
        assertEquals("a^2+b^2=c^2", formulas[1].latex)
        assertTrue(formulas[1].display)
        assertFalse(embedded.contains("$$"))
    }

    @Test
    fun `code spans and fenced blocks are not treated as math`() {
        val source = """
            `价格 ${'$'}x${'$'}`

            ```
            ${'$'}${'$'}y${'$'}${'$'}
            ```
        """.trimIndent()

        val embedded = MathSyntax.embedMarkdown(source)
        assertTrue(MathSyntax.formulasIn(embedded).isEmpty())
        assertTrue(embedded.contains("`价格 \$x\$`"))
    }

    @Test
    fun `escaped dollar stays plain text`() {
        val embedded = MathSyntax.embedMarkdown("价格：\\$5")
        assertTrue(MathSyntax.formulasIn(embedded).isEmpty())
        assertTrue(embedded.contains("$5"))
        assertFalse(embedded.contains("\\$"))
    }

    @Test
    fun `currency-like dollars are not treated as formulas`() {
        val embedded = MathSyntax.embedMarkdown("价格 \$5 和 \$10")
        assertTrue(MathSyntax.formulasIn(embedded).isEmpty())
    }

    @Test
    fun `encoded tokens do not contain newlines`() {
        val token = MathSyntax.encode("\\begin{aligned}\na &= b\n\\end{aligned}", display = true)
        assertFalse(token.contains('\n'))
        assertEquals("\\begin{aligned} a &= b \\end{aligned}", MathSyntax.decodeToken(token)?.latex)
    }

    @Test
    fun `plainText restores latex sources`() {
        val text = "前 " + MathSyntax.encode("x^2", display = false) + " 后"
        assertEquals("前 x^2 后", MathSyntax.plainText(text))
    }

    @Test
    fun `latex backslashes are preserved`() {
        val embedded = MathSyntax.embedMarkdown("\$\\frac{1}{2}\$")
        assertEquals("\\frac{1}{2}", MathSyntax.formulasIn(embedded).single().latex)
    }
}
