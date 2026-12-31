package com.elfmcys.yesstevemodel.util;

import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.net.URISyntaxException;

/** The links in a model come from whoever made it: only web pages are opened, and a broken address is no error. */
public final class WebLink {

    private WebLink() {
    }

    /** Null for anything but a well-formed http or https address with a host. */
    @Nullable
    public static URI parse(@Nullable String text) {
        if (text == null) {
            return null;
        }
        try {
            URI uri = new URI(text.strip());
            boolean web = "https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme());
            return web && uri.getHost() != null && !uri.getHost().isEmpty() ? uri : null;
        } catch (URISyntaxException e) {
            return null;
        }
    }
}
