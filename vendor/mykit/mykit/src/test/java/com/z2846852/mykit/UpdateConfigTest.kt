package com.z2846852.mykit
import org.junit.Test
import org.junit.Assert.*
class UpdateConfigTest {
    private val config=UpdateConfig("example/app","v0.1.","App.apk","App-updates.json")
    @Test fun versions(){ assertEquals(321,config.parseVersion("v0.1.321")) }
    @Test(expected=IllegalArgumentException::class) fun wrongPrefix(){ config.parseVersion("v0.2.321") }
    @Test(expected=IllegalArgumentException::class) fun wrongSuffix(){ config.parseVersion("v0.1.321-beta") }
    @Test(expected=IllegalArgumentException::class) fun invalidAsset(){ config.copy(apkAsset="../x.apk") }
    private val publicConfig=config.copy(requiresToken=false)
    @Test fun publicDirectDoesNotNeedApi(){
        assertEquals(143,publicConfig.resolveRelease({143},{error("API is rate limited")}))
        assertEquals("https://github.com/example/app/releases/latest/download/App-updates.json",publicConfig.latestManifestUrl())
        assertEquals("https://github.com/example/app/releases/download/v0.1.143/App.apk",publicConfig.pinnedAssetUrl(143,"App.apk"))
    }
    @Test fun transportFailureFallsBack(){
        assertEquals(143,publicConfig.resolveRelease({throw java.io.IOException("403")},{143}))
    }
    @Test fun privateNeverUsesPublicRoute(){
        assertEquals(143,config.resolveRelease({error("private asset must not use public route")},{143}))
    }
    @Test(expected=IllegalArgumentException::class) fun invalidManifestDoesNotFallBack(){
        publicConfig.resolveRelease({publicConfig.validateManifest(1,143,"Other.apk")},{error("must not fallback")})
    }
    @Test(expected=IllegalArgumentException::class) fun unsafePinnedAsset(){
        publicConfig.pinnedAssetUrl(143,"../App.apk")
    }
    @Test fun validManifest(){assertEquals(143,publicConfig.validateManifest(1,143,"App.apk"))}
    @org.junit.Test fun systemInstallerPreferenceIsOptIn() {
        val standard=UpdateConfig("owner/repo","v1.","app.apk","updates.json")
        org.junit.Assert.assertFalse(standard.preferSystemInstaller)
        org.junit.Assert.assertTrue(standard.copy(preferSystemInstaller=true).preferSystemInstaller)
    }
}
