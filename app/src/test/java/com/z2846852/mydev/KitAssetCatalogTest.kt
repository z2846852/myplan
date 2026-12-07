package com.z2846852.mydev

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KitAssetCatalogTest {
    private val hash="a".repeat(40)
    private fun blob(path:String,size:Long=200,type:String="blob")=
        JSONObject().put("type",type).put("path",path).put("sha",hash).put("size",size)
    private val icon="ui-assets/packs/utility-v1/icons/lucide/calendar.svg"
    private val game="game-assets/packs/space-v1/library/ships/ship 1.png"
    private val font="ui-assets/packs/utility-v1/fonts/inter/Inter.ttf"
    private fun sample():KitAssetCatalog {
        val tree=JSONArray().put(blob(icon)).put(blob(game,5000))
            .put(blob(font,4500)).put(blob("ui-assets/design/tokens.json")).put(blob("vendor/app.apk"))
            .put(blob("ui-assets/../icons/escaped.svg")).put(blob("game-assets/packs/hidden.svg",type="tree"))
            .put(blob(icon))
        return KitAssetCatalog.parse(hash,JSONObject().put("tree",tree))
    }
    @Test fun catalogOnlyIncludesKnownAssetTypesAndIgnoresDuplicates(){
        val rows=sample().assets
        assertEquals(4,rows.size)
        assertEquals(KitAssetKind.ICON,rows.first{it.path==icon}.kind)
        assertEquals(KitAssetKind.GAME,rows.first{it.path==game}.kind)
        assertEquals(KitAssetKind.FONT,rows.first{it.path==font}.kind)
        assertEquals(KitAssetKind.DESIGN,rows.first{it.path.endsWith("tokens.json")}.kind)
    }
    @Test fun filtersSearchPicklistAndSortBySizeCombine(){
        val data=sample()
        assertEquals(listOf(icon),data.filter("LUCIDE calendar",KitAssetKind.ICON,false,emptySet(),false).map{it.path})
        assertEquals(listOf(game,font),data.filter("",null,true,setOf(font,game),true).map{it.path})
        assertTrue(data.filter("ship",KitAssetKind.ICON,false,emptySet(),false).isEmpty())
    }
    @Test fun svgPreviewRejectsEntitiesAndOversizeDocuments(){
        val svg="<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 24 24\"><path d=\"M1 1L23 23\"/></svg>"
        assertEquals(svg,SvgAssetPreview.checkedText(("\uFEFF"+svg).toByteArray(Charsets.UTF_8)))
        assertThrows(IllegalArgumentException::class.java){
            SvgAssetPreview.checkedText(("<!DOCTYPE svg [<!ENTITY x SYSTEM 'file:///private'>]>"+svg).toByteArray())
        }
        assertThrows(IllegalArgumentException::class.java){SvgAssetPreview.checkedText(ByteArray(75001))}
    }
    @Test fun previewBoundAndTruncatedTrees(){
        assertTrue(sample().assets.first{it.path==game}.supportsPreview)
        assertFalse(sample().assets.first{it.path==font}.supportsPreview)
        assertFalse(KitAsset(icon,hash,80000,KitAssetKind.ICON).supportsPreview)
        assertFalse(KitAsset(game,hash,1600000,KitAssetKind.GAME).supportsPreview)
        assertThrows(IllegalArgumentException::class.java){
            KitAssetCatalog.parse(hash,JSONObject().put("truncated",true).put("tree",JSONArray()))
        }
    }
}
