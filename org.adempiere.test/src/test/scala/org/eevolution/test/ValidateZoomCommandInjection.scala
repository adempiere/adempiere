package org.eevolution.test

import scala.collection.mutable.ArrayBuffer

import org.adempiere.webui.component.{DrillCommand, ZoomCommand}
import org.adempiere.webui.event.{DrillEvent, ZoomEvent}
import org.compiere.model.MQuery
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import org.scalatest.GivenWhenThen
import org.scalatest.featurespec.AnyFeatureSpec
import org.zkoss.lang.Objects
import org.zkoss.zk.au.{AuRequest, Command}
import org.zkoss.zk.mesg.MZk
import org.zkoss.zk.ui.{Component, Desktop, UiException}
import org.zkoss.zk.ui.event.{Event, Events}

/** Behavioral regression tests for GHSA-qj66-crv5-8hgx. No database is used. */
class ValidateZoomCommandInjection extends AnyFeatureSpec with GivenWhenThen {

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
  private def run(zoomOrDrillCommand: Command, requestData: Array[String]): (ArrayBuffer[Event], Option[UiException], Component) = {
    val desktop = Mockito.mock(classOf[Desktop])
    val component = Mockito.mock(classOf[Component])
    val uuid = "validate-zoom-command-injection-component"
    Mockito.when(desktop.getComponentByUuidIfAny(uuid)).thenReturn(component)

    val request = new AuRequest(desktop, uuid, zoomOrDrillCommand, requestData)
    request.activate()

    val posted = ArrayBuffer.empty[Event]
    val events = Mockito.mockStatic(classOf[Events], new Answer[AnyRef] {
      override def answer(invocation: InvocationOnMock): AnyRef = {
        val arguments = invocation.getArguments
        if (arguments.length == 1) {
          arguments(0) match {
            case event: Event => posted += event
            case _ => ()
          }
        }
        null
      }
    })

    var failure: Option[UiException] = None
    try {
      zoomOrDrillCommand.process(request, false)
    } catch {
      case exception: UiException => failure = Some(exception)
    } finally {
      events.close()
    }
    (posted, failure, component)
  }

  private def assertRejected(zoomOrDrillCommand: Command, requestData: Array[String]): Unit = {
    val (posted, failure, _) = run(zoomOrDrillCommand, requestData)
    val exception = failure match {
      case Some(exception: UiException) => exception
      case unexpected =>
        fail(s"${zoomOrDrillCommand.getId} accepted invalid data ${requestData.mkString("[", ", ", "]")}: $unexpected")
    }
    assert(posted.isEmpty, s"${zoomOrDrillCommand.getId} posted an event for invalid data")

    val args = Array[Object](Objects.toString(requestData), zoomOrDrillCommand)
    val expected = new UiException(MZk.ILLEGAL_REQUEST_WRONG_DATA, args)
    assert(expected.getMessage != null && exception.getMessage == expected.getMessage,
      s"${zoomOrDrillCommand.getId} did not preserve the illegal-request error")
  }

  private def assertValid(zoomOrDrillCommand: Command, columnName: String, code: String, expectedEventType: Class[_]): Unit = {
    val (posted, failure, component) = run(zoomOrDrillCommand, Array(columnName, code))
    failure match {
      case None => ()
      case Some(exception: UiException) =>
        fail(s"${zoomOrDrillCommand.getId} rejected valid identifier $columnName: ${exception.getMessage}")
      case unexpected =>
        fail(s"${zoomOrDrillCommand.getId} returned an unexpected failure for $columnName: $unexpected")
    }
    assert(posted.size == 1, s"${zoomOrDrillCommand.getId} posted ${posted.size} events for $columnName")

    val event = posted.head match {
      case event if expectedEventType.isInstance(event) => event
      case unexpected =>
        val actualType = if (unexpected == null) "null" else unexpected.getClass.getName
        fail(s"${zoomOrDrillCommand.getId} posted $actualType, expected ${expectedEventType.getName}")
    }
    assert(event.getTarget == component, s"${zoomOrDrillCommand.getId} posted an event for the wrong component")

    val query = event.getData match {
      case query: MQuery => query
      case unexpected =>
        fail(s"${zoomOrDrillCommand.getId} event data is not an in-memory MQuery: $unexpected")
    }
    assert(query.getTableName == MQuery.getZoomTableName(columnName),
      s"${zoomOrDrillCommand.getId} query has table ${query.getTableName}, expected ${MQuery.getZoomTableName(columnName)}")
    val where = query.getWhereClause(false)
    assert(where.contains(columnName) && where.contains(code),
      s"${zoomOrDrillCommand.getId} query does not contain the requested restriction: $where")
  }

  Feature("Zoom and drill commands reject untrusted column identifiers") {

    Scenario("issue #4581: ZoomCommand rejects malformed identifiers without posting an event") {
      Given("malformed column identifiers")
      When("ZoomCommand processes the requests")
      rejectedColumns.foreach { columnName =>
        assertRejected(zoomCommand, Array(columnName, "123"))
      }
      Then("each request is rejected without posting an event")
    }

    Scenario("issue #4581: DrillCommand rejects malformed identifiers without posting an event") {
      Given("malformed column identifiers")
      When("DrillCommand processes the requests")
      rejectedColumns.foreach { columnName =>
        assertRejected(drillCommand, Array(columnName, "123"))
      }
      Then("each request is rejected without posting an event")
    }

    Scenario("issue #4581: the existing wrong-data illegal request is preserved") {
      Given("a missing code in the request data")
      When("the commands process the requests")
      assertRejected(zoomCommand, Array("C_Order_ID"))
      assertRejected(drillCommand, Array("C_Order_ID"))
      Then("the illegal-request error is preserved")
    }
  }

  Feature("Valid zoom and drill requests post in-memory queries") {

    Scenario("issue #4581: ZoomCommand posts ZoomEvent queries for valid identifiers") {
      Given("valid column and code pairs")
      When("ZoomCommand processes the requests")
      assertValid(zoomCommand, "C_Order_ID", "123", classOf[ZoomEvent])
      assertValid(zoomCommand, "Name", "Alice", classOf[ZoomEvent])
      Then("each request posts an in-memory ZoomEvent query")
    }

    Scenario("issue #4581: DrillCommand posts DrillEvent queries for valid identifiers") {
      Given("valid column and code pairs")
      When("DrillCommand processes the requests")
      assertValid(drillCommand, "C_Order_ID", "123", classOf[DrillEvent])
      assertValid(drillCommand, "Name", "Alice", classOf[DrillEvent])
      Then("each request posts an in-memory DrillEvent query")
    }
  }
}
