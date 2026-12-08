package com.z2846852.mydev

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal data class CachedKit(val snapshot:KitSnapshot,val checkedAt:Long)

/** No TTL-triggered network requests. Explicit refresh or first uncached visit only. */
internal object KitCachePolicy {
    fun shouldFetch(cached:CachedKit?,force:Boolean,loading:Boolean):Boolean =
        !loading && (force || cached==null)
    fun encode(value:CachedKit):String=JSONObject()
        .put("schema",3).put("sha",value.snapshot.sha).put("checkedAt",value.checkedAt)
        .put("rows",JSONArray(value.snapshot.rows.map{r->
            JSONObject().put("repo",r.repo).put("groups",JSONArray(r.groups.map{g->
                JSONObject().put("name",g.name).put("state",g.state.name).put("detail",g.detail).put("desiredBlobs",JSONObject(g.desiredBlobs))
            }))
        })).toString()
    fun decode(raw:String):CachedKit{
        val j=JSONObject(raw)
        require(j.getInt("schema")==3)
        val a=j.getJSONArray("rows")
        val rows=(0 until a.length()).map{i->
            val row=a.getJSONObject(i);val groups=row.getJSONArray("groups")
            KitRepo(row.getString("repo"),(0 until groups.length()).map{k->
                val g=groups.getJSONObject(k)
                val blobs=g.optJSONObject("desiredBlobs")?:JSONObject()
                KitGroup(g.getString("name"),KitState.valueOf(g.getString("state")),g.getString("detail"),blobs.keys().asSequence().associateWith{blobs.getString(it)})
            })
        }
        return CachedKit(KitSnapshot(j.getString("sha"),rows),j.getLong("checkedAt"))
    }
}
internal class KitCache(context:Context){
    private val prefs=context.getSharedPreferences("kit_cache_v2",Context.MODE_PRIVATE)
    private fun key(account:String)="snapshot/"+BulkRefreshPolicy.key(account)
    fun get(account:String):CachedKit?=prefs.getString(key(account),null)?.let{runCatching{KitCachePolicy.decode(it)}.getOrNull()}
    fun put(account:String,value:CachedKit){prefs.edit().putString(key(account),KitCachePolicy.encode(value)).apply()}
    fun clear(){prefs.edit().clear().apply()}
}
