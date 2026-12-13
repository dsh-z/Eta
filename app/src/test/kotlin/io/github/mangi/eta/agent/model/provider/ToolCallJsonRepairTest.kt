package io.github.mangi.eta.agent.model.provider

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolCallJsonRepairTest {
    @Test fun validObjectPassesThrough() {
        assertEquals("{\"a\":1}", ToolCallJsonRepair.repairToolArgumentsJson("{\"a\":1}"))
    }

    @Test fun stripsMarkdownFence() {
        assertEquals("{\"a\":1}", ToolCallJsonRepair.repairToolArgumentsJson("```json\n{\"a\":1}\n```"))
    }

    @Test fun removesTrailingCommas() {
        assertEquals("{\"a\":1}", ToolCallJsonRepair.repairToolArgumentsJson("{\"a\":1,}"))
        assertEquals("{\"a\":[1]}", ToolCallJsonRepair.repairToolArgumentsJson("{\"a\":[1,],}"))
    }

    @Test fun keepsCommaAndClosingBracketTextInsideString() {
        assertEquals(
            "{\"text\":\"literal ,} and ,] value\",\"x\":1}",
            ToolCallJsonRepair.repairToolArgumentsJson("{\"text\":\"literal ,} and ,] value\",\"x\":1,}"),
        )
    }

    @Test fun closesTruncatedBracketsAndQuote() {
        assertEquals("{\"a\":\"text\"}", ToolCallJsonRepair.repairToolArgumentsJson("{\"a\":\"text"))
    }

    @Test fun extractsFirstObjectFromConcatenatedJson() {
        assertEquals("{\"a\":1}", ToolCallJsonRepair.repairToolArgumentsJson("{\"a\":1}{\"b\":2}"))
    }

    @Test fun blankInputReturnsEmptyObject() {
        assertEquals("{}", ToolCallJsonRepair.repairToolArgumentsJson("  \n  "))
    }
}
