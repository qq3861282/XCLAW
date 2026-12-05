package com.apk.claw.android.channel.wechat
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
class FinalResultOutboxTest {
 @Test fun failedFinalSurvivesRestartAndWaitsForFreshInboundOnBusinessRejection() {
  val file=Files.createTempDirectory("final-outbox").resolve("queue.json").toFile(); var now=1000L
  val first=FinalResultOutbox(file){now}; first.enqueue("a","u","task","真实结束结果")
  val item=first.claim("a").single(); first.failed(item,true)
  now+=3600000; val restarted=FinalResultOutbox(file){now}
  assertTrue(restarted.claim("a").isEmpty()); val retry=restarted.claim("a","u",true).single()
  assertEquals("真实结束结果",retry.text); assertEquals(item.id,retry.id)
  restarted.accepted(retry); assertEquals(0,FinalResultOutbox(file){now}.pending("a"))
 }
 @Test fun transientNetworkFailureBacksOffAndRetiredWorkerCannotEraseNewAttempt() {
  val file=Files.createTempDirectory("final-outbox").resolve("queue.json").toFile();var now=1000L
  val box=FinalResultOutbox(file){now};box.enqueue("a","u","task","failed")
  val old=box.claim("a").single();box.failed(old,false);assertTrue(box.claim("a").isEmpty())
  now+=60000;val next=box.claim("a").single();box.release("a");val newest=box.claim("a").single()
  box.accepted(next);assertEquals(1,box.pending("a"));box.accepted(newest);assertEquals(0,box.pending("a"))
 }
 @Test fun queueIsScopedToBindingAndDuplicateCompletionDoesNotCreateExtraEntries() {
  val file=Files.createTempDirectory("final-outbox").resolve("queue.json").toFile();val box=FinalResultOutbox(file)
  repeat(2){box.enqueue("a","u","task","done")};assertEquals(1,box.pending("a"))
  assertTrue(box.claim("other","u",true).isEmpty()); assertEquals(1,box.claim("a").size)
  assertTrue(box.claim("a").isEmpty())
 }
}
