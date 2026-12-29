/** ****************************************************************************
  * Product: Adempiere ERP & CRM Smart Business Solution                       *
  * This program is free software, you can redistribute it and/or modify it    *
  * under the terms version 2 of the GNU General Public License as published   *
  * by the Free Software Foundation. This program is distributed in the hope   *
  * that it will be useful, but WITHOUT ANY WARRANTY, without even the implied *
  * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
  * See the GNU General Public License for more details.                       *
  * You should have received a copy of the GNU General Public License along    *
  * with this program; if not, write to the Free Software Foundation, Inc.,    *
  * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                     *
  * For the text or an alternative of this public license, you may reach us    *
  * Copyright (C) 2026 ADempiere Foundation, All Rights Reserved.              *
  * ****************************************************************************/

package org.eevolution.test

import java.io.{PrintWriter, StringWriter}
import java.lang.reflect.{InvocationHandler, Method, Proxy}
import java.util.{Collections, Locale, Properties}
import scala.collection.mutable.HashMap
import javax.servlet.{ServletContext, ServletOutputStream, WriteListener}
import javax.servlet.http.{
  HttpServlet,
  HttpServletRequest,
  HttpServletResponse,
  HttpSession
}

import org.compiere.mobile.MobileSessionCtx
import org.compiere.util.WebSessionCtx
import org.scalatest.GivenWhenThen
import org.scalatest.featurespec.AnyFeatureSpec

/**
  * Regression tests for GHSA-m4xh-c26c-qx8j: every gated servlet entry point
  * delegates its authentication check to
  * `WebSessionCtx.requireAuthenticated` / `MobileSessionCtx.requireAuthenticated`.
  * These specs pin the behaviour of those two helpers directly, with no
  * database writes and no real servlet container.
  *
  * The servlet API types are stubbed with `java.lang.reflect.Proxy` handlers
  * (no Mockito on the test classpath). A real session context is built through
  * the private `HttpServletRequest` constructor, so the tests exercise the
  * same construction path the production `get(request)` helpers use; only
  * afterwards is the public `ctx` field manipulated to set up the
  * authenticated / unauthenticated states.
  *
  * Rejection paths call `WebUtil.createTimeoutPage` /
  * `MobileUtil.createTimeoutPage`, which in turn call
  * `WebSessionCtx.get(request)` / `MobileSessionCtx.get(request)`. The
  * proxies therefore have to survive a second round of request access:
  * `getParameter` / `getCharacterEncoding` / `getCookies` (language setup),
  * `getSession(false)` / `getServletContext().getInitParameterNames()`
  * (context construction) and `getWriter()` (response rendering).
  *
  * The web context is built with context path "/adempiere" and the mobile
  * context with "/mobile": each `setWStore(String)` short-circuits on its own
  * context path, so neither constructor falls through to an `MStore` lookup.
  */
class ValidateWebSessionAuthentication extends AnyFeatureSpec with AdempiereTestCase with GivenWhenThen {

  /** Fallback return value for stub methods the production code never reads. */
  private def defaultReturn(returnType: Class[_]): AnyRef = returnType match {
    case java.lang.Boolean.TYPE => java.lang.Boolean.FALSE
    case java.lang.Byte.TYPE    => java.lang.Byte.valueOf(0.toByte)
    case java.lang.Short.TYPE   => java.lang.Short.valueOf(0.toShort)
    case java.lang.Character.TYPE => java.lang.Character.valueOf(' ')
    case java.lang.Integer.TYPE => Integer.valueOf(0)
    case java.lang.Long.TYPE    => java.lang.Long.valueOf(0L)
    case java.lang.Float.TYPE   => java.lang.Float.valueOf(0f)
    case java.lang.Double.TYPE  => java.lang.Double.valueOf(0d)
    case _                      => null
  }

  /** Handles the `Object` methods every proxy receives, so logging or
    * string concatenation on a stub never returns null. */
  private def handleObjectMethod(proxy: AnyRef, method: Method,
      args: Array[AnyRef], label: String): Option[AnyRef] =
    if (!method.getDeclaringClass.isAssignableFrom(classOf[Object]))
      None
    else if (method.getName == "toString" && method.getParameterCount == 0)
      Some(label)
    else if (method.getName == "hashCode" && method.getParameterCount == 0)
      Some(Integer.valueOf(System.identityHashCode(proxy)))
    else if (method.getName == "equals" && method.getParameterCount == 1)
      Some(java.lang.Boolean.valueOf(proxy eq args(0)))
    else None

  /** ServletContext with no init parameters, as the constructors expect. */
  private def servletContextStub(): ServletContext =
    Proxy.newProxyInstance(
      getClass.getClassLoader,
      Array(classOf[ServletContext]),
      new InvocationHandler {
        override def invoke(proxy: AnyRef, method: Method,
            args: Array[AnyRef]): AnyRef =
          handleObjectMethod(proxy, method, args, "StubServletContext").orElse {
            if (method.getName == "getInitParameterNames" && args == null)
              Some(Collections.emptyEnumeration[java.lang.String]())
            else if (method.getName == "getInitParameter" && args != null)
              None // fall through to default (null)
            else None
          }.getOrElse(defaultReturn(method.getReturnType))
      }
    ).asInstanceOf[ServletContext]

  /** HashMap-backed session state shared by the session and request proxies. */
  private final class SessionState {
    val attributes: HashMap[String, AnyRef] = new HashMap[String, AnyRef]()
    val servletContext: ServletContext = servletContextStub()
    val session: HttpSession = Proxy.newProxyInstance(
      getClass.getClassLoader,
      Array(classOf[HttpSession]),
      new InvocationHandler {
        override def invoke(proxy: AnyRef, method: Method,
            args: Array[AnyRef]): AnyRef =
          handleObjectMethod(proxy, method, args, "StubHttpSession").orElse {
            if (method.getName == "getAttribute" && args != null
                && args.length == 1 && args(0).isInstanceOf[String])
              Some(attributes.get(args(0).asInstanceOf[String]).orNull)
            else if (method.getName == "setAttribute" && args != null
                && args.length == 2 && args(0).isInstanceOf[String]) {
              attributes.put(args(0).asInstanceOf[String], args(1))
              Some(null)
            }
            else if (method.getName == "removeAttribute" && args != null
                && args.length == 1 && args(0).isInstanceOf[String]) {
              attributes.remove(args(0).asInstanceOf[String])
              Some(null)
            }
            else if (method.getName == "getServletContext" && args == null)
              Some(servletContext)
            else if (method.getName == "getId" && args == null)
              Some("test-session-id")
            else if (method.getName == "isNew" && args == null)
              Some(java.lang.Boolean.FALSE)
            else if (method.getName == "getAttributeNames" && args == null)
              Some(Collections.emptyEnumeration[java.lang.String]())
            else if (method.getName == "invalidate" && args == null)
              Some(null)
            else None
          }.getOrElse(defaultReturn(method.getReturnType))
      }
    ).asInstanceOf[HttpSession]
  }

  /** Request stub. `sessionState` is `None` for the no-session case: both
    * `getSession(false)` and `getSession(true)` return null, so
    * `WebSessionCtx.get` / `MobileSessionCtx.get` return null instead of
    * trying to construct a context without a session. */
  private def requestStub(contextPath: String,
      sessionState: Option[SessionState]): HttpServletRequest =
    Proxy.newProxyInstance(
      getClass.getClassLoader,
      Array(classOf[HttpServletRequest]),
      new InvocationHandler {
        override def invoke(proxy: AnyRef, method: Method,
            args: Array[AnyRef]): AnyRef =
          handleObjectMethod(proxy, method, args, "StubHttpServletRequest").orElse {
            if (method.getName == "getContextPath" && args == null)
              Some(contextPath)
            else if (method.getName == "getRemoteAddr" && args == null)
              Some("127.0.0.1")
            else if (method.getName == "getServerName" && args == null)
              Some("localhost")
            else if (method.getName == "getLocale" && args == null)
              Some(Locale.ENGLISH)
            else if (method.getName == "getSession" && args != null
                && args.length == 1 && args(0).isInstanceOf[java.lang.Boolean])
              Some(sessionState.map(_.session).orNull)
            else if (method.getName == "getCharacterEncoding" && args == null)
              Some("UTF-8")
            else if (method.getName == "setCharacterEncoding" && args != null)
              Some(null)
            else if (method.getName == "getParameter" && args != null)
              None // default null: no language parameter
            else if (method.getName == "getCookies" && args == null)
              None // default null: no cookies
            else if (method.getName == "getParameterNames" && args == null)
              Some(Collections.emptyEnumeration[java.lang.String]())
            else None
          }.getOrElse(defaultReturn(method.getReturnType))
      }
    ).asInstanceOf[HttpServletRequest]

  /** Capturing response stub. `createResponse` only uses `setHeader`,
    * `setContentType` and `getWriter`, but `getOutputStream` returns a
    * no-op stream rather than throwing in case any code path asks for it. */
  private final class ResponseStub {
    val output: StringWriter = new StringWriter()
    val response: HttpServletResponse = Proxy.newProxyInstance(
      getClass.getClassLoader,
      Array(classOf[HttpServletResponse]),
      new InvocationHandler {
        override def invoke(proxy: AnyRef, method: Method,
            args: Array[AnyRef]): AnyRef =
          handleObjectMethod(proxy, method, args, "StubHttpServletResponse").orElse {
            if (method.getName == "getWriter" && args == null)
              Some(new PrintWriter(output))
            else if (method.getName == "getOutputStream" && args == null)
              Some(new ServletOutputStream {
                override def write(b: Int): Unit = ()
                override def isReady: Boolean = true
                override def setWriteListener(listener: WriteListener): Unit = ()
              })
            else if (method.getName == "getCharacterEncoding" && args == null)
              Some("UTF-8")
            else if (method.getName == "setHeader" || method.getName == "addHeader"
                || method.getName == "setContentType" || method.getName == "addCookie"
                || method.getName == "setStatus" || method.getName == "setCharacterEncoding")
              Some(null)
            else None
          }.getOrElse(defaultReturn(method.getReturnType))
      }
    ).asInstanceOf[HttpServletResponse]

    def captured: String = output.toString
  }

  /** Minimal servlet for the `servlet` argument; only `getClass().getName`
    * is read by the timeout-page code. */
  private final class StubServlet extends HttpServlet {
    override def doGet(request: HttpServletRequest,
        response: HttpServletResponse): Unit = ()
    override def doPost(request: HttpServletRequest,
        response: HttpServletResponse): Unit = ()
  }

  /** A request/session/response triple wired together for one scenario. */
  private final class Fixture(contextPath: String, withSession: Boolean) {
    val sessionState: Option[SessionState] =
      if (withSession) Some(new SessionState) else None
    val request: HttpServletRequest = requestStub(contextPath, sessionState)
    val responseStub: ResponseStub = new ResponseStub()
    val servlet: HttpServlet = new StubServlet()
  }

  private def newWebSessionCtx(request: HttpServletRequest): WebSessionCtx = {
    val constructor = classOf[WebSessionCtx]
      .getDeclaredConstructor(classOf[HttpServletRequest])
    constructor.setAccessible(true)
    constructor.newInstance(request).asInstanceOf[WebSessionCtx]
  }

  private def newMobileSessionCtx(request: HttpServletRequest): MobileSessionCtx = {
    val constructor = classOf[MobileSessionCtx]
      .getDeclaredConstructor(classOf[HttpServletRequest])
    constructor.setAccessible(true)
    constructor.newInstance(request).asInstanceOf[MobileSessionCtx]
  }

  Feature("WebSessionCtx.isAuthenticated") {

    Scenario("be false when ctx is null") {
      val fixture = new Fixture("/adempiere", withSession = true)
      val webSessionCtx = newWebSessionCtx(fixture.request)
      webSessionCtx.ctx = null
      assert(!webSessionCtx.isAuthenticated)
    }

    Scenario("be false when ctx has no #AD_Session_ID") {
      val fixture = new Fixture("/adempiere", withSession = true)
      val webSessionCtx = newWebSessionCtx(fixture.request)
      assert(webSessionCtx.ctx != null)
      assert(webSessionCtx.ctx.getProperty("#AD_Session_ID") == null)
      assert(!webSessionCtx.isAuthenticated)
    }

    Scenario("be true when #AD_Session_ID is set") {
      val fixture = new Fixture("/adempiere", withSession = true)
      val webSessionCtx = newWebSessionCtx(fixture.request)
      webSessionCtx.ctx.setProperty("#AD_Session_ID", "test-session-id")
      assert(webSessionCtx.isAuthenticated)
    }
  }

  Feature("WebSessionCtx.requireAuthenticated") {

    Scenario("return the stored context when it is authenticated") {
      val fixture = new Fixture("/adempiere", withSession = true)
      val webSessionCtx = newWebSessionCtx(fixture.request)
      webSessionCtx.ctx.setProperty("#AD_Session_ID", "test-session-id")
      fixture.sessionState.get.attributes.put(WebSessionCtx.NAME, webSessionCtx)

      val result = WebSessionCtx.requireAuthenticated(
        fixture.request, fixture.responseStub.response, fixture.servlet)

      assert(result != null)
      assert(result eq webSessionCtx)
      assert(fixture.responseStub.captured.isEmpty,
        "an authenticated request must not render a timeout page")
    }

    Scenario("return null and render a timeout page when the stored context is unauthenticated") {
      val fixture = new Fixture("/adempiere", withSession = true)
      val webSessionCtx = newWebSessionCtx(fixture.request)
      // No #AD_Session_ID: the context is stored but unauthenticated.
      fixture.sessionState.get.attributes.put(WebSessionCtx.NAME, webSessionCtx)

      val result = WebSessionCtx.requireAuthenticated(
        fixture.request, fixture.responseStub.response, fixture.servlet)

      assert(result == null)
      val captured = fixture.responseStub.captured
      assert(captured.nonEmpty, "a rejection must render a timeout page")
      assert(captured.contains("Timeout"),
        s"expected the timeout page to contain 'Timeout', got: $captured")
    }

    Scenario("return null and render a timeout page when the request has no session") {
      val fixture = new Fixture("/adempiere", withSession = false)

      val result = WebSessionCtx.requireAuthenticated(
        fixture.request, fixture.responseStub.response, fixture.servlet)

      assert(result == null)
      val captured = fixture.responseStub.captured
      assert(captured.nonEmpty, "a rejection must render a timeout page")
      assert(captured.contains("Timeout"),
        s"expected the timeout page to contain 'Timeout', got: $captured")
    }
  }

  Feature("MobileSessionCtx.isAuthenticated") {

    Scenario("be false when ctx is null") {
      val fixture = new Fixture("/mobile", withSession = true)
      val mobileSessionCtx = newMobileSessionCtx(fixture.request)
      mobileSessionCtx.ctx = null
      assert(!mobileSessionCtx.isAuthenticated)
    }

    Scenario("be false when ctx has no #AD_Session_ID") {
      val fixture = new Fixture("/mobile", withSession = true)
      val mobileSessionCtx = newMobileSessionCtx(fixture.request)
      assert(mobileSessionCtx.ctx != null)
      assert(mobileSessionCtx.ctx.getProperty("#AD_Session_ID") == null)
      assert(!mobileSessionCtx.isAuthenticated)
    }

    Scenario("be true when #AD_Session_ID is set") {
      val fixture = new Fixture("/mobile", withSession = true)
      val mobileSessionCtx = newMobileSessionCtx(fixture.request)
      mobileSessionCtx.ctx.setProperty("#AD_Session_ID", "test-session-id")
      assert(mobileSessionCtx.isAuthenticated)
    }
  }

  Feature("MobileSessionCtx.requireAuthenticated") {

    Scenario("return the stored context when it is authenticated") {
      val fixture = new Fixture("/mobile", withSession = true)
      val mobileSessionCtx = newMobileSessionCtx(fixture.request)
      mobileSessionCtx.ctx.setProperty("#AD_Session_ID", "test-session-id")
      fixture.sessionState.get.attributes.put(MobileSessionCtx.NAME, mobileSessionCtx)

      val result = MobileSessionCtx.requireAuthenticated(
        fixture.request, fixture.responseStub.response, fixture.servlet)

      assert(result != null)
      assert(result eq mobileSessionCtx)
      assert(fixture.responseStub.captured.isEmpty,
        "an authenticated request must not render a timeout page")
    }

    Scenario("return null and render a timeout page when the stored context is unauthenticated") {
      val fixture = new Fixture("/mobile", withSession = true)
      val mobileSessionCtx = newMobileSessionCtx(fixture.request)
      // No #AD_Session_ID: the context is stored but unauthenticated.
      fixture.sessionState.get.attributes.put(MobileSessionCtx.NAME, mobileSessionCtx)

      val result = MobileSessionCtx.requireAuthenticated(
        fixture.request, fixture.responseStub.response, fixture.servlet)

      assert(result == null)
      val captured = fixture.responseStub.captured
      assert(captured.nonEmpty, "a rejection must render a timeout page")
      assert(captured.contains("Timeout"),
        s"expected the timeout page to contain 'Timeout', got: $captured")
    }

    Scenario("return null and render a timeout page when the request has no session") {
      val fixture = new Fixture("/mobile", withSession = false)

      val result = MobileSessionCtx.requireAuthenticated(
        fixture.request, fixture.responseStub.response, fixture.servlet)

      assert(result == null)
      val captured = fixture.responseStub.captured
      assert(captured.nonEmpty, "a rejection must render a timeout page")
      assert(captured.contains("Timeout"),
        s"expected the timeout page to contain 'Timeout', got: $captured")
    }
  }
}
