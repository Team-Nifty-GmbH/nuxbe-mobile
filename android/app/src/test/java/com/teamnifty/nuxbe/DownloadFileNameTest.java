package com.teamnifty.nuxbe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class DownloadFileNameTest {

    @Test
    public void readsTheExtendedName() {
        assertEquals("Aufträge 12.pdf", DownloadFileName.extended(
                "attachment; filename=\"Auftrage 12.pdf\"; filename*=utf-8''Auftr%C3%A4ge%2012.pdf"));
        assertEquals("a+b.pdf", DownloadFileName.extended("attachment; filename*=UTF-8''a+b.pdf; size=3"));
    }

    @Test
    public void neverLeavesTheFolder() {
        assertEquals(".._.._evil.pdf", DownloadFileName.extended("attachment; filename*=utf-8''..%2F..%5Cevil.pdf"));
        assertNull(DownloadFileName.extended("attachment; filename*=utf-8''.."));
    }

    @Test
    public void leavesTheRestToAndroid() {
        assertNull(DownloadFileName.extended("attachment; filename=\"plain.pdf\""));
        assertNull(DownloadFileName.extended("attachment; filename*=utf-8''%zz"));
        assertNull(DownloadFileName.extended(null));
    }
}
