package com.prudii.mail.rules

import org.junit.Assert.assertEquals
import org.junit.Test

class PictureUrlTest {
    @Test fun spaceInside() = assertEquals("https://a.example.test/my%20pic.png", PictureUrl.ascii("https://a.example.test/my pic.png"))
    @Test fun controlsGo() = assertEquals("https://a.example.test/x.png", PictureUrl.ascii(" https://a.example.\ttest/x.\npng "))
    @Test fun idnHost() = assertEquals("https://xn--bcher-kva.example/x", PictureUrl.ascii("https://bücher.example/x"))
    @Test fun umlautPath() = assertEquals("https://a.example.test/%C3%A4.png", PictureUrl.ascii("https://a.example.test/ä.png"))
    @Test fun portAndQuery() = assertEquals("https://a.example.test:8443/x?a=b%20c#f", PictureUrl.ascii("https://a.example.test:8443/x?a=b c#f"))
    @Test fun schemeRelative() = assertEquals("//a.example.test/x%20y", PictureUrl.ascii("//a.example.test/x y"))
}
