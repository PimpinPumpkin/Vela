package app.vela.core.placedata

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartnerPageRouteTest {
    @Test fun `google order and reserve pages open in the app`() {
        assertTrue(PartnerPageRoute.isGooglePartnerPage("https://www.google.com/searchviewer/42?cvd=abc&hl=en-US"))
        assertTrue(PartnerPageRoute.isGooglePartnerPage("https://www.google.com/maps/reserve/v/dine/c/kKOZgU5_9RE?source=pa"))
        assertTrue(PartnerPageRoute.isGooglePartnerPage("https://www.google.ca/searchviewer/42?x=1"))
    }

    @Test fun `provider and look-alike links do not`() {
        assertFalse(PartnerPageRoute.isGooglePartnerPage("https://www.doordash.com/store/sample-cafe-sacramento-99807/?pickup=true"))
        assertFalse(PartnerPageRoute.isGooglePartnerPage("https://www.google.com/maps/place/x"))
        assertFalse(PartnerPageRoute.isGooglePartnerPage("http://www.google.com/searchviewer/42"))
        assertFalse(PartnerPageRoute.isGooglePartnerPage("https://www.google.com.evil.example/searchviewer/42"))
        assertFalse(PartnerPageRoute.isGooglePartnerPage("https://evil.example/www.google.com/searchviewer/42"))
        assertFalse(PartnerPageRoute.isGooglePartnerPage("not a url"))
    }

    @Test fun `only the two page kinds and blank stay in the page`() {
        assertTrue(PartnerPageRoute.staysInPage("about:blank"))
        assertTrue(PartnerPageRoute.staysInPage("https://www.google.com/searchviewer/42?cvd=1"))
        assertFalse(PartnerPageRoute.staysInPage("https://support.google.com/websearch/?p=food_ordering"))
        assertFalse(PartnerPageRoute.staysInPage("https://accounts.google.com/ServiceLogin"))
    }

    @Test fun `raw characters, bare host, no trailing slash and the consent screens`() {
        assertTrue(PartnerPageRoute.isGooglePartnerPage("https://www.google.com/maps/reserve/v/dine/c/x?a=[1]|2&q=a b"))
        assertTrue(PartnerPageRoute.isGooglePartnerPage("https://google.com/searchviewer/42"))
        assertTrue(PartnerPageRoute.isGooglePartnerPage("https://www.google.com/maps/reserve?hl=en"))
        assertFalse(PartnerPageRoute.isGooglePartnerPage("https://www.google.com/maps/reserve/../../url?q=x"))
        assertFalse(PartnerPageRoute.isGooglePartnerPage("https://www.google.com/maps/reservefoo"))
        assertTrue(PartnerPageRoute.staysInPage("https://consent.google.com/m?continue=x"))
        assertTrue(PartnerPageRoute.staysInPage("https://www.google.com/sorry/index?continue=x"))
        assertFalse(PartnerPageRoute.staysInPage("https://consent.google.com.evil.example/m"))
    }

    @Test fun `web links are http or https with a host`() {
        assertTrue(PartnerPageRoute.isWebLink("https://www.ubereats.com/store/x"))
        assertTrue(PartnerPageRoute.isWebLink("http://example.com/a"))
        assertFalse(PartnerPageRoute.isWebLink("intent://x#Intent;end"))
        assertFalse(PartnerPageRoute.isWebLink("tel:+19165550100"))
    }
}
