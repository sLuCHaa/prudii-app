package com.prudii.mail.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecipientsTest {
    @Test
    fun parse() {
        val list = parseAddresses("\"Klein, Mara\" <mara@example.test>; b@example.test\nc@example.test")
        assertEquals(listOf("mara@example.test", "b@example.test", "c@example.test"), list.map { it.address })
        assertEquals("Klein, Mara", list[0].name)
        assertEquals("", list[1].name)
    }

    @Test
    fun parseSkipsEmptyPartsAndKeepsAngleOnly() {
        val list = parseAddresses(" ,; <a@example.test> ,\r\n Bob <b@example.test>,")
        assertEquals(listOf("a@example.test", "b@example.test"), list.map { it.address })
        assertEquals(listOf("", "Bob"), list.map { it.name })
    }

    @Test
    fun unusable() {
        assertNull(usableAddress("müller@example.test"))
        assertNull(usableAddress("a@b"))
        assertNull(usableAddress("a b@example.test"))
        assertNull(usableAddress(""))
    }

    @Test
    fun usableConvertsDomain() {
        assertEquals("a@xn--mnchen-3ya.example.test", usableAddress("a@münchen.example.test"))
        assertEquals("a@example.test", usableAddress(" a@example.test "))
    }
}
