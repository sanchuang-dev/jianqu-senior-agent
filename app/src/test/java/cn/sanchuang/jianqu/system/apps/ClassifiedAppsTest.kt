package cn.sanchuang.jianqu.system.apps

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ClassifiedAppsTest {
    private val body=Json.parseToJsonElement("""{"apps":[
      {"packageName":"com.example.video","category":"LIFE_BENEFITS","sortOrder":2,"functionalCategory":{"name":"视频","column":"CONTENT_AV","sortOrder":3}},
      {"packageName":"com.example.music","category":null,"sortOrder":1,"functionalCategory":{"name":"音乐","column":"CONTENT_AV","sortOrder":1}},
      {"packageName":"com.example.news","category":"LIFE_BENEFITS","sortOrder":4,"functionalCategory":{"name":"新闻","column":"CONTENT_NEWS","sortOrder":2}},
      {"packageName":"com.example.legacy","category":"LIFE_BENEFITS","sortOrder":0}
    ]}""").jsonObject

    @Test fun independentPlacementAndSystemIntersection(){
        val av=ClassifiedApps.placements(body,"CONTENT_AV")
        assertEquals(listOf("com.example.music","com.example.video"),av.map{it.packageName})
        assertEquals(listOf("com.example.video"),ClassifiedApps.visible(av,listOf("com.example.video","com.example.video","com.example.unlisted")){it}.map{it.second})
        assertEquals(setOf("com.example.video","com.example.news","com.example.legacy"),ClassifiedApps.placements(body,"LIFE_BENEFITS").map{it.packageName}.toSet())
        assertEquals(listOf("com.example.news"),ClassifiedApps.placements(body,"CONTENT_NEWS").map{it.packageName})
        assertTrue(ClassifiedApps.placements(body,"SERVICES").isEmpty())
        assertTrue(ClassifiedApps.visible(av,emptyList<String>()){it}.isEmpty())
    }
}
