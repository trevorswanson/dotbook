package dotbook

import dotbook.core.*

/** The same made-up journal the browser tests use. */
object Demo {
    const val TODAY = "2027-03-10"

    fun fill(j: Journal) {
        var n = 1.0
        val edits = ArrayList<Edit>()
        fun item(
            kind: Kind,
            text: String,
            log: String,
            vararg f: Pair<String, Any?>,
            id: String = "seed%04d".format(n.toInt()),
        ): String {
            edits +=
                Edit(
                    id,
                    "item",
                    mapOf(
                        "kind" to v(kind.name),
                        "text" to v(text),
                        "log" to v(log),
                        "order" to v(n),
                        "created" to v(n),
                    ) + f.associate { it.first to v(it.second) },
                )
            n++
            return id
        }
        fun mark(id: String, log: String, to: String) {
            edits +=
                Edit(
                    "mark:$id:${log.replaceFirst('/', ':')}",
                    "mark",
                    mapOf("item" to v(id), "log" to v(log), "to" to v(to), "order" to v(n++)),
                )
        }
        edits += Edit("kitchen", "collection", mapOf("title" to v("Kitchen remodel"), "order" to v(1)))
        edits += Edit("books", "collection", mapOf("title" to v("Books to read"), "order" to v(2)))
        edits += Edit("trip", "collection", mapOf("title" to v("Lake trip"), "order" to v(3)))
        val t = "d/$TODAY"
        val done = java.time.Instant.parse("2027-03-04T15:00:00Z").toEpochMilli()
        item(Kind.task, "Call the plumber about the sink", t, "star" to true, id = "plumber")
        item(Kind.event, "Standup", t, "date" to TODAY, "time" to "09:30")
        item(Kind.note, "Sink cabinet is 60 cm wide, not 80", t)
        item(Kind.task, "Renew the parking permit", t, "done" to done)
        item(Kind.note, "Put the paint samples up by the window", t, "idea" to true)
        item(Kind.task, "Pay the water bill", t, "date" to "2027-03-12", "by" to true)
        mark(item(Kind.event, "School concert", "f/2027-04", "date" to "2027-04-22", "time" to "18:30"), t, "f/2027-04")
        val boiler = item(Kind.task, "Compare boiler quotes", "d/2027-03-08")
        for (d in listOf("2027-03-02", "2027-03-04", "2027-03-05")) mark(boiler, "d/$d", "d/2027-03-08")
        item(Kind.task, "Send Dana the agenda", "d/2027-03-09")
        item(Kind.event, "Dinner at Lena and Jo", "d/2027-03-06")
        item(Kind.note, "Lena knows a good tiler", "d/2027-03-06", "star" to true)
        item(Kind.task, "Order the cabinet doors", "d/2027-03-03", "done" to done)
        item(Kind.task, "Get the bikes serviced", "m/2027-03")
        item(Kind.event, "Car inspection", "d/2027-03-18", "date" to "2027-03-18", "time" to "08:00")
        item(Kind.task, "Renew passports", "f/2027-06")
        item(Kind.event, "Lake trip", "f/2027-07", "date" to "2027-07-09")
        item(Kind.task, "Learn to bake sourdough", "f/someday")
        item(Kind.task, "Pick the countertop", "c/kitchen", "date" to "2027-03-16", "by" to true)
        val tiles = item(Kind.task, "Order tiles", "c/kitchen")
        item(Kind.note, "Two boxes extra for cuts", "c/kitchen", "parent" to tiles)
        mark("plumber", "c/kitchen", t)
        for ((id, name, goal) in
            listOf(Triple("h1", "Read", 7), Triple("h2", "Walk outside", 5), Triple("h3", "No phone after ten", 5))) {
            edits += Edit(id, "habit", mapOf("name" to v(name), "goal" to v(goal), "order" to v(n++)))
            for (d in 1..10) if (d % 3 != 0)
                "2027-03-%02d".format(d).let {
                    edits += Edit("tick:$id:$it", "tick", mapOf("habit" to v(id), "date" to v(it), "on" to v(true)))
                }
        }
        fun review(id: String, day: String, vararg a: String) {
            edits +=
                Edit(
                    id,
                    "review",
                    mapOf("done" to v(java.time.Instant.parse(day + "T15:00:00Z").toEpochMilli())) +
                        a.mapIndexed { i, t -> "a${i + 1}" to v(t) },
                )
        }
        review("m:2026-12", "2027-01-02", "Two weeks with everyone in one house", "Saying yes to every invitation")
        review("w:2027-02-08", "2027-02-15", "Swam twice")
        review(
            "w:2027-02-22",
            "2027-03-01",
            "The cabinets are ordered",
            "Too many calls in the mornings",
            "Pick the tiles",
        )
        j.store.edit(edits)
    }
}
