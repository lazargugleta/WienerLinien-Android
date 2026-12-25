package com.wienerlinien.app.model

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import org.junit.Test

class DisruptionsTest {

    // 2026-12-25T16:30+0100
    private val now = 1798212600000L

    /** Shortened entries of a real trafficInfoList response. */
    private val items = Gson().fromJson(
        """{"data":{"trafficInfos":[
        {"refTrafficInfoCategoryId":1,"name":"ftazS_575","title":"Schönbrunn","relatedLines":["U4"],"relatedStops":[4426],
         "time":{"start":"2027-01-22T01:15:00.000+0100","end":"2027-01-22T05:15:00.000+0100"},
         "attributes":{"status":"außer Betrieb","reason":"Voraussichtlich bis 28.12.2026 außer Betrieb!","ausVon":"22.01.2027 01:15"}},
        {"refTrafficInfoCategoryId":1,"name":"planned","title":"Planned","relatedLines":["U4"],"relatedStops":[4426],
         "time":{"start":"2027-01-22T01:15:00.000+0100","end":"2027-01-22T05:15:00.000+0100"},
         "attributes":{"status":"außer Betrieb","reason":"Wartung"}},
        {"refTrafficInfoCategoryId":1,"name":"ftazS_519","title":"Handelskai","relatedLines":["U6"],"relatedStops":[4643],
         "time":{"start":"2027-01-10T20:45:00.000+0100","end":"2027-01-11T00:45:00.000+0100"},
         "attributes":{"status":"außer Betrieb","reason":"Störung bekannt, erforderliche Maßnahmen wurden eingeleitet."}},
        {"refTrafficInfoCategoryId":1,"name":"ftazS_1303911","title":"Schottentor","relatedLines":["U2"],"relatedStops":[4203,4212],
         "attributes":{"status":"außer Betrieb","reason":"Störung bekannt."}},
        {"refTrafficInfoCategoryId":2,"name":"I20261225-0010-F01","parentName":"I20261225-0010","title":"U4: Schadhaftes Fahrzeug",
         "time":{"start":"2026-12-25T14:30:00.000+0100"},"attributes":{"relatedLineTypes":{"U4":"ptMetro"}},
         "relatedLines":["U4"],"relatedStops":[4427]},
        {"refTrafficInfoCategoryId":2,"name":"I20261225-0010-F02","parentName":"I20261225-0010","title":"U4: Schadhaftes Fahrzeug",
         "relatedLines":["U4"]},
        {"refTrafficInfoCategoryId":3,"name":"R293-474","title":"Bauarbeiten","relatedLines":["74A"],"relatedStops":[293],
         "time":{"start":"2026-12-25T00:00:23.000+0100","end":"2026-12-25T23:59:59.000+0100"}},
        {"refTrafficInfoCategoryId":3,"name":"old","title":"Vorbei","relatedStops":[293],
         "time":{"start":"2026-12-24T00:00:00.000+0100","end":"2026-12-24T23:59:59.000+0100"}}
        ]}}""",
        TrafficInfoResponse::class.java
    ).data!!.trafficInfos!!

    private fun names(rbl: Int, vararg lines: String) =
        disruptionsForStop(items, rbl, lines.toList(), now).map { it.name }

    private fun stop(rbl: Int, line: String? = null, served: String? = null) = SavedStop(
        rblNumber = rbl, stopName = "Stop", lineName = line, lineType = null,
        direction = null, platformLines = served, customLabel = null
    )

    @Test
    fun liftsAreShownAtTheirStopAfterTheDisruptions() {
        assertThat(names(4426, "u4"))
            .containsExactly("I20261225-0010-F01", "I20261225-0010-F02", "ftazS_575").inOrder()
        assertThat(names(4203)).containsExactly("ftazS_1303911")
        assertThat(names(4643)).containsExactly("ftazS_519")
        // Same line, other stop
        assertThat(names(1, "U2")).isEmpty()
    }

    @Test
    fun stopNoticesAreShownAtTheirStopWhileTheyAreCurrent() {
        assertThat(names(293, "74A")).containsExactly("R293-474")
        assertThat(names(294, "74A")).isEmpty()
    }

    @Test
    fun alertsReportEachIncidentOnceAndOnlyForSavedLines() {
        fun alerts(vararg stops: SavedStop) = disruptionAlerts(items, stops.toList(), now).map { it.incidentKey }

        assertThat(alerts(stop(4426, line = "U4"), stop(1, served = "U4, 57A"))).containsExactly("I20261225-0010")
        // The user picked another line at a stop that the U4 serves too
        assertThat(alerts(stop(4427, line = "57A", served = "U4,57A"))).isEmpty()
        assertThat(alerts(stop(293, line = "74A"), stop(4203, line = "U2"))).isEmpty()
        assertThat(alerts()).isEmpty()
    }
}
