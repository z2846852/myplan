package com.z2846852.mykit
import org.junit.Test
import org.junit.Assert.*
class UpdateConfigTest {
    private val config=UpdateConfig("example/app","v0.1.","App.apk","App-updates.json")
    @Test fun versions(){ assertEquals(321,config.parseVersion("v0.1.321")) }
    @Test(expected=IllegalArgumentException::class) fun wrongPrefix(){ config.parseVersion("v0.2.321") }
    @Test(expected=IllegalArgumentException::class) fun wrongSuffix(){ config.parseVersion("v0.1.321-beta") }
    @Test(expected=IllegalArgumentException::class) fun invalidAsset(){ config.copy(apkAsset="../x.apk") }
}
