package com.bydassistantng.apps

import com.bydassistantng.media.ScreenNode
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenToolTest {
    private fun node(text: String, top: Int, clickable: Boolean = true, pkg: String = "app", cls: String = "", left: Int = 0) =
        ScreenNode(pkg, "", text, "", clickable, left, top, left + 200, top + 60, cls)

    @Test
    fun itemsAreTheAppsPressableThingsTopToBottomWithTheTextInside() {
        val card = node("", 300)
        val nodes = listOf(
            node("12:00", 0, pkg = "com.android.systemui"),
            node("Dexter", 310, clickable = false).copy(right = 150, bottom = 340),
            card,
            node("Buscar", 100),
            node("", 50, cls = "android.widget.EditText"),
        )
        val items = ScreenTool.items(nodes)
        assertEquals(listOf("", "Buscar", "Dexter"), items.map { it.label })
        assertEquals(true, items[0].field)
    }

    @Test
    fun typeableDropsAccentsAndShellCharacters() {
        assertEquals("cafe%sdo%sJoao", ScreenTool.typeable("café do João"))
        assertEquals("rm%s-rf", ScreenTool.typeable("rm -rf; \"`$"))
    }
}
