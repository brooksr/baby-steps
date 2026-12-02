package com.babysteps.internal

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class InternalProtocolTest {
    @Test fun retriesKeepTheirIdentityAndUseQueuedRevisions() {
        val meta=JSONObject().put("revisions",JSONObject().put("tasks:task",2))
        val input=JSONObject().put("op","saveTask").put("input",JSONObject().put("id","task").put("title","Example").put("notes",JSONObject.NULL))
        val first=InternalProtocol.command(input,meta,JSONArray())
        assertEquals(2,first.getInt("expectedRevision")); assertTrue(first.getJSONObject("patch").isNull("notes"))
        input.put("_internalCommand",first)
        assertEquals(first,InternalProtocol.command(input,meta,JSONArray()))
        val second=InternalProtocol.command(JSONObject(input.toString()).apply { remove("_internalCommand") },meta,JSONArray().put(input))
        assertEquals(3,second.getInt("expectedRevision")); assertNotEquals(first.getString("operationId"),second.getString("operationId"))
    }
    private fun queuedEdit(id: String,revision: Int,updatedAt: String,queuedAt: String?=null)=JSONObject().put("op","updateEvent")
        .put("event",JSONObject().put("id",id).put("updatedAt",updatedAt)).apply { queuedAt?.let { put("queuedAt",it) } }
        .put("_internalCommand",JSONObject().put("collection","events").put("id",id).put("expectedRevision",revision).put("operationId","op-1"))

    @Test fun aConflictWithThisPhonesOwnEarlierWriteGoesAgainOnTop() {
        // The household case: two quick edits of one sleep, a read landing between them lowered the stored revision.
        val op=queuedEdit("sleep",1,"2026-12-01T14:56:59.904Z")
        val own=JSONObject().put("events:sleep",2)
        assertEquals(InternalProtocol.Conflict.REBASE,InternalProtocol.resolveConflict(op,2,own,"2026-12-01T14:56:55.588Z"))
        // Even when our own write's server stamp is later than the edit's (a long-queued follow-up edit).
        assertEquals(InternalProtocol.Conflict.REBASE,InternalProtocol.resolveConflict(op,2,own,"2026-12-01T15:30:00Z"))
    }

    @Test fun anotherDevicesConflictIsDecidedByTheLaterEdit() {
        val op=queuedEdit("sleep",1,"2026-12-01T14:00:00Z",queuedAt="2026-12-01T14:00:01Z")
        assertEquals(InternalProtocol.Conflict.REBASE,InternalProtocol.resolveConflict(op,2,JSONObject(),"2026-12-01T13:59:00Z"))
        assertEquals(InternalProtocol.Conflict.SUPERSEDED,InternalProtocol.resolveConflict(op,2,JSONObject(),"2026-12-01T14:05:00Z"))
        // Our own revision is not the current one: someone wrote after us.
        assertEquals(InternalProtocol.Conflict.SUPERSEDED,InternalProtocol.resolveConflict(op,3,JSONObject().put("events:sleep",2),"2026-12-01T14:05:00Z"))
        // Nothing to compare against keeps the queue stopped rather than guessing.
        assertEquals(InternalProtocol.Conflict.STOP,InternalProtocol.resolveConflict(op,2,JSONObject(),null))
    }

    @Test fun aStaleReadNeverLowersARevisionAWriteRecorded() {
        val merged=InternalProtocol.mergeRevisions(JSONObject().put("events:a",2).put("events:b",1),JSONObject().put("events:a",1).put("events:b",4).put("events:c",1))
        assertEquals(2,merged.getInt("events:a")); assertEquals(4,merged.getInt("events:b")); assertEquals(1,merged.getInt("events:c"))
        val command=JSONObject().put("expectedRevision",1).put("operationId","old")
        InternalProtocol.rebase(command,2)
        assertEquals(2,command.getInt("expectedRevision")); assertNotEquals("old",command.getString("operationId"))
    }

    @Test fun watchPayloadHasCanonicalFieldsAndOriginalTimestamp() {
        val meta=JSONObject().put("data",JSONObject().put("profiles",JSONArray().put(JSONObject().put("id","baby").put("kind","child"))))
        val request=JSONObject().put("type","feed").put("method","bottle").put("amount",3.0).put("timestamp","2026-10-16T01:00:00-07:00")
        val command=InternalProtocol.watchCommand(request,meta,"")
        assertEquals("2026-10-16T08:00:00Z",command.getJSONObject("patch").getString("startedAt"))
        assertEquals(3.0,command.getJSONObject("patch").getDouble("amountOz"),0.0)
        assertEquals("baby",command.getJSONObject("patch").getString("babyId"))
        assertEquals(0,command.getInt("expectedRevision"))
    }

    @Test fun watchLogsAsTheChosenPersonOnlyWhileTheyAreOffered() {
        val loggers=JSONArray().put(JSONObject().put("id","brooks").put("name","Brooks")).put(JSONObject().put("id","jenni").put("name","Jenni"))
        val meta=JSONObject().put("actorProfileId","brooks").put("loggers",loggers)
            .put("data",JSONObject().put("profiles",JSONArray().put(JSONObject().put("id","baby").put("kind","child"))))
        fun request()=JSONObject().put("type","diaper").put("diaperType","wet").put("timestamp","2026-10-16T01:00:00-07:00")
        assertEquals("jenni",InternalProtocol.watchCommand(request(),meta,"","jenni").getJSONObject("patch").getString("caregiverId"))
        assertFalse(InternalProtocol.watchCommand(request(),meta,"","gone").getJSONObject("patch").has("caregiverId"))
        assertFalse(InternalProtocol.watchCommand(request(),meta,"").getJSONObject("patch").has("caregiverId"))
        assertEquals("Jenni",InternalProtocol.logAs(meta,"jenni")?.name)
        assertEquals("Brooks",InternalProtocol.logAs(meta,"gone")?.name)
        assertEquals(null,InternalProtocol.logAs(JSONObject(),"jenni"))
    }
}
