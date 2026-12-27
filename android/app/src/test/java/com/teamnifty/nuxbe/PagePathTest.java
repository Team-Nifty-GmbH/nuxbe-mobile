package com.teamnifty.nuxbe;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PagePathTest {

    @Test
    public void acceptsPages() {
        for (String path : new String[]{"/", "/orders/1", "/orders?a=1#b", "/search?q=login-mobile",
                "/search?url=https://other.example", "/search?type=App\\Models\\Order", "/a%20b", "/a+b"}) {
            assertTrue(path, PagePath.isValid(path));
        }
    }

    @Test
    public void rejectsTheRest() {
        for (String path : new String[]{null, "", "orders", ".other.example/", "@other.example/",
                "//other.example/", "/\\other.example/", "/\t/other.example/", "/.//other.example/",
                "/a/..//other.example/", "/%2e//other.example/", "/.\\/other.example/", "/a\nb",
                "/login-mobile?redirect=/x", "/%6cogin-mobile", "/a/../login-mobile", "/%zz"}) {
            assertFalse(path, PagePath.isValid(path));
        }
    }
}
