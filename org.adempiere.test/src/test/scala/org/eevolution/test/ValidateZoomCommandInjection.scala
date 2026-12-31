package org.eevolution.test

import scala.collection.mutable.ArrayBuffer

import org.adempiere.webui.component.{DrillCommand, ZoomCommand}
import org.adempiere.webui.event.{DrillEvent, ZoomEvent}
import org.compiere.model.MQuery
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import org.scalatest.featurespec.AnyFeatureSpec
import org.zkoss.lang.Objects
import org.zkoss.zk.au.{AuRequest, Command}
import org.zkoss.zk.mesg.MZk
import org.zkoss.zk.ui.{Component, Desktop, UiException}
import org.zkoss.zk.ui.event.{Event, Events}

/** Behavioral regression tests for GHSA-qj66-crv5-8hgx. No database is used. */
class ValidateZoomCommandInjection extends AnyFeatureSpec {

  // Command registers itself globally. Keep one instance of each command per suite instance.
  private val commandPrefix = s"validate-zoom-command-injection-${System.identityHashCode(this)}"
  private lazy val zoomCommand = new ZoomCommand(s"$commandPrefix-zoom", 0)
  private lazy val drillCommand = new DrillCommand(s"$commandPrefix-drill", 0)

  private val rejectedColumns = Seq[String](
    null,
    "",
    "C_Order_ID; DROP TABLE C_Order; --",
    "C_Order_ID' OR '1'='1",
    " C_Order_ID",
    "C_Order_ID ",
    "C_Order_ID\t",
    "C_Order_ID\n"
  )

  /** Run a real command with a resolved mock component and capture posted events. */
  private def run(command: Command, data: Array[String]): (ArrayBuffer[Event], Option[UiException], Component) = {
    val desktop = Mockito.mock(classOf[Desktop])
    val component = Mockito.mock(classOf[Component])
    val uuid = "validate-zoom-command-injection-component"
    Mockito.when(desktop.getComponentByUuidIfAny(uuid)).thenReturn(component)

    val request = new AuRequest(desktop, uuid, command, data)
    request.activate()

    val posted = ArrayBuffer.empty[Event]
    val events = Mockito.mockStatic(classOf[Events], new Answer[AnyRef] {
      override def answer(invocation: InvocationOnMock): AnyRef = {
        val arguments = invocation.getArguments
        if (arguments.length == 1 && arguments(0).isInstanceOf[Event])
          posted += arguments(0).asInstanceOf[Event]
        null
      }
    })

    var failure: Option[UiException] = None
    try {
      command.process(request, false)
    } catch {
      case exception: UiException => failure = Some(exception)
    } finally {
      events.close()
    }
    (posted, failure, component)
  }

  private def assertRejected(command: Command, data: Array[String]): Unit = {
    val (posted, failure, _) = run(command, data)
    assert(failure.isDefined, s"${command.getId} accepted invalid data ${data.mkString("[", ", ", "]")}")
    assert(posted.isEmpty, s"${command.getId} posted an event for invalid data")

    val args = Array[Object](Objects.toString(data), command)
    val expected = new UiException(MZk.ILLEGAL_REQUEST_WRONG_DATA, args)
    assert(expected.getMessage != null && failure.get.getMessage == expected.getMessage,
      s"${command.getId} did not preserve the illegal-request error")
  }

  private def assertValid(command: Command, column: String, code: String, eventType: Class[_]): Unit = {
    val (posted, failure, component) = run(command, Array(column, code))
    assert(failure.isEmpty, s"${command.getId} rejected valid identifier $column: ${failure.map(_.getMessage).getOrElse("")}")
    assert(posted.size == 1, s"${command.getId} posted ${posted.size} events for $column")

    val event = posted.head
    assert(eventType.isInstance(event), s"${command.getId} posted ${event.getClass.getName}, expected ${eventType.getName}")
    assert(event.getTarget == component, s"${command.getId} posted an event for the wrong component")

    val data = event.getData
    assert(data.isInstanceOf[MQuery], s"${command.getId} event data is not an in-memory MQuery")
    val query = data.asInstanceOf[MQuery]
    assert(query.getTableName == MQuery.getZoomTableName(column),
      s"${command.getId} query has table ${query.getTableName}, expected ${MQuery.getZoomTableName(column)}")
    val where = query.getWhereClause(false)
    assert(where.contains(column) && where.contains(code),
      s"${command.getId} query does not contain the requested restriction: $where")
  }

  Feature("Zoom and drill commands reject untrusted column identifiers") {

    Scenario("ZoomCommand rejects malformed identifiers without posting an event") {
      rejectedColumns.foreach { column =>
        assertRejected(zoomCommand, Array(column, "123"))
      }
    }

    Scenario("DrillCommand rejects malformed identifiers without posting an event") {
      rejectedColumns.foreach { column =>
        assertRejected(drillCommand, Array(column, "123"))
      }
    }

    Scenario("the existing wrong-data illegal request is preserved") {
      assertRejected(zoomCommand, Array("C_Order_ID"))
      assertRejected(drillCommand, Array("C_Order_ID"))
    }
  }

  Feature("Valid zoom and drill requests post in-memory queries") {

    Scenario("ZoomCommand posts ZoomEvent queries for valid identifiers") {
      assertValid(zoomCommand, "C_Order_ID", "123", classOf[ZoomEvent])
      assertValid(zoomCommand, "Name", "Alice", classOf[ZoomEvent])
    }

    Scenario("DrillCommand posts DrillEvent queries for valid identifiers") {
      assertValid(drillCommand, "C_Order_ID", "123", classOf[DrillEvent])
      assertValid(drillCommand, "Name", "Alice", classOf[DrillEvent])
    }
  }
}
