package com.z2846852.mydev
import org.junit.Assert.*
import org.junit.Test
class KitAssetPackTest {
    @Test fun groupPacksAndLimitRepresentatives() {
        val assets=(0..7).map { KitAsset("ui-assets/packs/ui/icons/$it.svg", "$it", 20, KitAssetKind.ICON) } +
            KitAsset("game-assets/packs/cards/card.png","game",100,KitAssetKind.GAME)
        val packs=KitAssetCatalog("sample",assets).packs(assets)
        assertEquals(2,packs.size)
        val ui=packs.single{it.title=="ui"}
        assertEquals(8,ui.assets.size)
        assertEquals(3,ui.representative.size)
    }
}
