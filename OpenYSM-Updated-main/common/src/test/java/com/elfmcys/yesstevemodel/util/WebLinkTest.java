package com.elfmcys.yesstevemodel.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/** C11: the links in a model are written by a stranger. */
class WebLinkTest {

    @Test
    void webPagesOpen() {
        assertEquals("https://space.bilibili.com/1?a=b", WebLink.parse(" https://space.bilibili.com/1?a=b ").toString());
        assertNotNull(WebLink.parse("HTTP://example.com"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "file:///Applications/Calculator.app", "smb://host/share", "javascript:alert(1)", "ms-settings:", "https:", "https://", "https:///x",
            "https://exa mple.com", "http://[", "https://a/%zz", "QQ 123456", "example.com"})
    void nothingElseDoes(String text) {
        assertNull(WebLink.parse(text));
    }
}
