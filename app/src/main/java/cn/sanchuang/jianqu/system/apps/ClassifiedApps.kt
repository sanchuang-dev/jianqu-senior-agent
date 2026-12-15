package cn.sanchuang.jianqu.system.apps

import kotlinx.serialization.json.*

/** The server chooses placement; Android alone decides whether an app is launchable. */
internal object ClassifiedApps {
    data class Placement(val packageName:String,val group:String?,val groupOrder:Long,val order:Long)
    fun placements(body:JsonObject,column:String):List<Placement> =
        body.getValue("apps").jsonArray.mapNotNull { element ->
            val app=element.jsonObject
            val category=app["functionalCategory"] as? JsonObject
            val benefits=app["category"]==JsonPrimitive("LIFE_BENEFITS")
            val included=if(column=="LIFE_BENEFITS")benefits else category?.get("column")==JsonPrimitive(column)
            if(!included)null else Placement(app.getValue("packageName").jsonPrimitive.content,
                category?.get("name")?.jsonPrimitive?.content,
                category?.get("sortOrder")?.jsonPrimitive?.long?:0,
                app.getValue("sortOrder").jsonPrimitive.long)
        }.sortedWith(compareBy<Placement>{it.groupOrder}.thenBy{it.group.orEmpty()}.thenBy{it.order}.thenBy{it.packageName})

    fun <T> visible(placements:List<Placement>,installed:List<T>,packageName:(T)->String):List<Pair<Placement,T>> {
        val byPackage=installed.groupBy(packageName)
        return placements.mapNotNull { placement -> byPackage[placement.packageName]?.firstOrNull()?.let { placement to it } }
    }
}
