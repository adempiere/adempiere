/** ****************************************************************************
  * Product: Adempiere ERP & CRM Smart Business Solution                       *
  * This program is free software; you can redistribute it and/or modify it    *
  * under the terms version 2 of the GNU General Public License as published   *
  * by the Free Software Foundation. This program is distributed in the hope   *
  * that it will be useful, but WITHOUT ANY WARRANTY; without even the implied *
  * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
  * See the GNU General Public License for more details.                       *
  * You should have received a copy of the GNU General Public License along    *
  * with this program; if not, write to the Free Software Foundation, Inc.,    *
  * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                     *
  * For the text or an alternative of this public license, you may reach us    *
  * Copyright (C) 2003-2016 e-Evolution,SC. All Rights Reserved.               *
  * Contributor(s): Victor Perez www.e-evolution.com                           *
  * ****************************************************************************/

package org.eevolution.test

import java.lang.reflect.{InvocationHandler, Method, Proxy}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}
import java.util.{Collections, Locale, Properties}
import javax.servlet.http.{HttpServletRequest, HttpServletResponse, HttpSession}
import scala.collection.mutable.{HashMap, Map => MutableMap}

import org.compiere.model.MSession
import org.compiere.util.{WebInfo, WebLogin, WebSessionCtx, WebUser, WebUtil}
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import org.mockito.{ArgumentMatchers, MockedStatic, Mockito}
import org.scalatest.GivenWhenThen
import org.scalatest.featurespec.AnyFeatureSpec

/** Regression coverage for the existing-user Submit password-change gate. */
class ValidateWebLoginPasswordChange extends AnyFeatureSpec with GivenWhenThen {

  private val oldPassword = "old-password"
  private val newPassword = "new-password"

  private def defaultReturn(returnType: Class[_]): AnyRef = returnType match {
    case java.lang.Boolean.TYPE => java.lang.Boolean.FALSE
    case java.lang.Byte.TYPE => java.lang.Byte.valueOf(0.toByte)
    case java.lang.Short.TYPE => java.lang.Short.valueOf(0.toShort)
    case java.lang.Character.TYPE => java.lang.Character.valueOf(' ')
    case java.lang.Integer.TYPE => Integer.valueOf(0)
    case java.lang.Long.TYPE => java.lang.Long.valueOf(0L)
    case java.lang.Float.TYPE => java.lang.Float.valueOf(0f)
    case java.lang.Double.TYPE => java.lang.Double.valueOf(0d)
    case _ => null
  }

  private def objectMethod(proxy: AnyRef, method: Method,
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

  private def verification(body: => Unit): MockedStatic.Verification =
    new MockedStatic.Verification {
      override def apply(): Unit = body
    }

  /** A mock WebUser with separate pending and persisted password state. */
  private final class UserState(val id: Int, initialPassword: String = oldPassword) {
    var loggedIn = false
    var acceptedPassword = initialPassword
    var pendingPassword = initialPassword
    var storedPassword = initialPassword
    val user: WebUser = Mockito.mock(classOf[WebUser])

    Mockito.when(user.getAD_User_ID()).thenReturn(id)
    Mockito.when(user.isLoggedIn()).thenAnswer(new Answer[Boolean] {
      override def answer(invocation: InvocationOnMock): Boolean = loggedIn
    })
    Mockito.when(user.login(ArgumentMatchers.nullable(classOf[String])))
      .thenAnswer(new Answer[Boolean] {
        override def answer(invocation: InvocationOnMock): Boolean = {
          val candidate = invocation.getArgument[String](0)
          loggedIn = candidate != null && candidate.nonEmpty && candidate == acceptedPassword
          loggedIn
        }
      })
    Mockito.when(user.getPassword()).thenAnswer(new Answer[String] {
      override def answer(invocation: InvocationOnMock): String = pendingPassword
    })
    Mockito.doAnswer(new Answer[Object] {
      override def answer(invocation: InvocationOnMock): Object = {
        pendingPassword = invocation.getArgument[String](0)
        null
      }
    }).when(user).setPassword(ArgumentMatchers.nullable(classOf[String]))
    Mockito.when(user.save()).thenAnswer(new Answer[Boolean] {
      override def answer(invocation: InvocationOnMock): Boolean = {
        storedPassword = pendingPassword
        acceptedPassword = storedPassword
        true
      }
    })
  }

  private final class UpdateRecorder {
    var calls = 0
    var passwordUpdates = 0
  }

  private final case class Result(message: String, storedPassword: String,
      loggedIn: Boolean, updateCalls: Int, passwordUpdates: Int)

  private def sessionStub(attributes: HashMap[String, AnyRef]): HttpSession =
    Proxy.newProxyInstance(
      getClass.getClassLoader,
      Array(classOf[HttpSession]),
      new InvocationHandler {
        override def invoke(proxy: AnyRef, method: Method,
            args: Array[AnyRef]): AnyRef =
          objectMethod(proxy, method, args, "StubHttpSession").orElse {
            if (method.getName == "getAttribute" && args != null)
              Some(attributes.get(args(0).asInstanceOf[String]).orNull)
            else if (method.getName == "setAttribute" && args != null) {
              attributes.put(args(0).asInstanceOf[String], args(1))
              Some(null)
            } else if (method.getName == "removeAttribute" && args != null) {
              attributes.remove(args(0).asInstanceOf[String])
              Some(null)
            } else if (method.getName == "getId" && args == null)
              Some("test-session-id")
            else if (method.getName == "getAttributeNames" && args == null)
              Some(Collections.emptyEnumeration[java.lang.String]())
            else if (method.getName == "isNew" && args == null)
              Some(java.lang.Boolean.FALSE)
            else None
          }.getOrElse(defaultReturn(method.getReturnType))
      }
    ).asInstanceOf[HttpSession]

  private def requestStub(parameters: Map[String, String],
      session: HttpSession): HttpServletRequest =
    Proxy.newProxyInstance(
      getClass.getClassLoader,
      Array(classOf[HttpServletRequest]),
      new InvocationHandler {
        override def invoke(proxy: AnyRef, method: Method,
            args: Array[AnyRef]): AnyRef =
          objectMethod(proxy, method, args, "StubHttpServletRequest").orElse {
            if (method.getName == "getParameter" && args != null)
              Some(parameters.get(args(0).asInstanceOf[String]).orNull)
            else if (method.getName == "getSession")
              Some(session)
            else if (method.getName == "getRemoteAddr" && args == null)
              Some("127.0.0.1")
            else if (method.getName == "getRemoteHost" && args == null)
              Some("localhost")
            else if (method.getName == "getScheme" && args == null)
              Some("http")
            else if (method.getName == "getServerName" && args == null)
              Some("localhost")
            else if (method.getName == "getServerPort" && args == null)
              Some(Integer.valueOf(80))
            else if (method.getName == "getContextPath" && args == null)
              Some("")
            else if (method.getName == "getCharacterEncoding" && args == null)
              Some("UTF-8")
            else if (method.getName == "getLocale" && args == null)
              Some(Locale.ENGLISH)
            else if (method.getName == "getParameterNames" && args == null)
              Some(Collections.emptyEnumeration[java.lang.String]())
            else None
          }.getOrElse(defaultReturn(method.getReturnType))
      }
    ).asInstanceOf[HttpServletRequest]

  private def responseStub(): HttpServletResponse =
    Proxy.newProxyInstance(
      getClass.getClassLoader,
      Array(classOf[HttpServletResponse]),
      new InvocationHandler {
        override def invoke(proxy: AnyRef, method: Method,
            args: Array[AnyRef]): AnyRef =
          objectMethod(proxy, method, args, "StubHttpServletResponse")
            .getOrElse(defaultReturn(method.getReturnType))
      }
    ).asInstanceOf[HttpServletResponse]

  private final class Fixture(state: UserState, parameters: Map[String, String],
      addressConfirm: Boolean, authenticated: Boolean, mode: String) {
    val ctx = new Properties()
    val attributes = HashMap[String, AnyRef]()
    if (authenticated) {
      state.loggedIn = true
      attributes.put(WebInfo.NAME, new WebInfo(ctx, state.user))
    }
    val session = sessionStub(attributes)
    val request = requestStub(parameters, session)
    val response = responseStub()
    val login = new WebLogin(request, response, ctx)
    login.init()
    login.setMode(mode)
    login.setAddressConfirm(addressConfirm)

    def message: String = {
      val value = attributes.get(WebSessionCtx.HDR_MESSAGE).orNull
      Option(value).map(_.toString).orNull
    }
  }

  /** Run the real WebLogin action with only persistence/session boundaries mocked. */
  private def runAction(state: UserState, parameters: Map[String, String],
      addressConfirm: Boolean, authenticated: Boolean = false,
      mode: String = "Submit"): Result = {
    val recorder = new UpdateRecorder
    val webUsers = Mockito.mockStatic(classOf[WebUser])
    val webUtils = Mockito.mockStatic(classOf[WebUtil])
    val sessions = Mockito.mockStatic(classOf[MSession])
    try {
      webUsers.when(verification {
        WebUser.get(ArgumentMatchers.any(classOf[Properties]), ArgumentMatchers.anyString(),
          ArgumentMatchers.nullable(classOf[String]), ArgumentMatchers.anyBoolean())
        ()
      }).thenReturn(state.user)
      webUtils.when(verification {
        WebUtil.getParameter(ArgumentMatchers.any(classOf[HttpServletRequest]),
          ArgumentMatchers.anyString())
        ()
      }).thenAnswer(new Answer[String] {
        override def answer(invocation: InvocationOnMock): String = {
          val request = invocation.getArgument[HttpServletRequest](0)
          val name = invocation.getArgument[String](1)
          request.getParameter(name)
        }
      })
      webUtils.when(verification {
        WebUtil.updateFields(ArgumentMatchers.any(classOf[HttpServletRequest]),
          ArgumentMatchers.any(classOf[WebUser]), ArgumentMatchers.anyBoolean())
        ()
      }).thenAnswer(new Answer[Boolean] {
        override def answer(invocation: InvocationOnMock): Boolean = {
          val request = invocation.getArgument[HttpServletRequest](0)
          val user = invocation.getArgument[WebUser](1)
          val updatePassword = invocation.getArgument[Boolean](2)
          recorder.calls += 1
          if (updatePassword) {
            recorder.passwordUpdates += 1
            user.setPassword(request.getParameter("PasswordNew"))
          }
          user.save()
        }
      })

      val fixture = new Fixture(state, parameters, addressConfirm, authenticated, mode)
      fixture.login.action()
      assert(state.pendingPassword == state.storedPassword, "unsaved password")
      val expectedSaves = if (mode == "password" || recorder.calls > 0) 1 else 0
      Mockito.verify(state.user, Mockito.times(expectedSaves)).save()
      Result(fixture.message, state.storedPassword, state.loggedIn,
        recorder.calls, recorder.passwordUpdates)
    } finally {
      sessions.close()
      webUtils.close()
      webUsers.close()
    }
  }

  private def existingUserParameters(currentPassword: String = null,
      includeNewPassword: Boolean = true): Map[String, String] = {
    val parameters = MutableMap(
      "EMail" -> "user@example.test",
      "Name" -> "Example User",
      "Address" -> "Example Address",
      "City" -> "Example City",
      "Postal" -> "12345")
    if (currentPassword != null)
      parameters.put("Password", currentPassword)
    if (includeNewPassword)
      parameters.put("PasswordNew", newPassword)
    parameters.toMap
  }

  Feature("existing-user Submit password changes require authorization") {
    Scenario("reject unauthenticated AddressConfirm with PasswordNew") {
      Given("an existing user with an unauthenticated AddressConfirm request")
      val state = new UserState(42)
      When("the Submit action receives a new password")
      val result = runAction(state, existingUserParameters(), addressConfirm = true)

      Then("the stored password remains unchanged")
      assert(result.storedPassword == oldPassword,
        s"expected $oldPassword but stored password was ${result.storedPassword}")
      And("no password update is recorded")
      assert(result.passwordUpdates == 0,
        s"expected no password updates but recorded ${result.passwordUpdates}")
      And("the request is rejected with an authentication error")
      assert(result.message != "Password changed",
        s"unexpected success message: ${result.message}")
      assert(result.message == "Email/Password not correct",
        s"expected authentication error but message was ${result.message}")
    }

    Scenario("reject blank and incorrect current passwords with AddressConfirm") {
      Given("an existing user with a blank or incorrect current password")
      Seq("", "wrong-password").foreach { currentPassword =>
        val state = new UserState(42)
        When("the Submit action receives the current password with AddressConfirm")
        val result = runAction(state,
          existingUserParameters(currentPassword), addressConfirm = true)

        Then("the stored password remains unchanged")
        assert(result.storedPassword == oldPassword,
          s"expected $oldPassword but stored password was ${result.storedPassword}")
        And("no password update is recorded")
        assert(result.passwordUpdates == 0,
          s"expected no password updates but recorded ${result.passwordUpdates}")
        And("the request is rejected with an authentication error")
        assert(result.message == "Email/Password not correct",
          s"expected authentication error for current password '$currentPassword' " +
            s"but message was ${result.message}")
      }
    }

    Scenario("allow an authenticated session to confirm an address without a password field") {
      Given("an authenticated session and an address confirmation without a password field")
      val state = new UserState(42)
      When("the Submit action confirms the address")
      val result = runAction(state,
        existingUserParameters(includeNewPassword = false),
        addressConfirm = true, authenticated = true)

      Then("the address update is recorded")
      assert(result.updateCalls == 1,
        s"expected one update call but recorded ${result.updateCalls}")
      And("no password update is recorded")
      assert(result.passwordUpdates == 0,
        s"expected no password updates but recorded ${result.passwordUpdates}")
      And("the stored password remains unchanged")
      assert(result.storedPassword == oldPassword,
        s"expected $oldPassword but stored password was ${result.storedPassword}")
      And("the request does not report an authentication error")
      assert(result.message != "Email/Password not correct",
        s"unexpected authentication error: ${result.message}")
    }

    Scenario("allow an authenticated session to change a password without the current password") {
      Given("an authenticated existing user")
      val state = new UserState(42)
      When("the Submit action changes the password without the current password")
      val result = runAction(state, existingUserParameters(),
        addressConfirm = true, authenticated = true)

      Then("the stored password is changed")
      assert(result.storedPassword == newPassword,
        s"expected $newPassword but stored password was ${result.storedPassword}")
      And("one password update is recorded")
      assert(result.passwordUpdates == 1,
        s"expected one password update but recorded ${result.passwordUpdates}")
      And("the request reports a successful password change")
      assert(result.message == "Password changed",
        s"expected successful password change but message was ${result.message}")
    }

    Scenario("allow a correct-current-password Submit change") {
      Given("an existing user with the correct current password")
      val state = new UserState(42)
      When("the Submit action changes the password without AddressConfirm")
      val result = runAction(state,
        existingUserParameters(oldPassword), addressConfirm = false)

      Then("the stored password is changed")
      assert(result.storedPassword == newPassword,
        s"expected $newPassword but stored password was ${result.storedPassword}")
      And("one password update is recorded")
      assert(result.passwordUpdates == 1,
        s"expected one password update but recorded ${result.passwordUpdates}")
      And("the request reports a successful password change")
      assert(result.message == "Password changed",
        s"expected successful password change but message was ${result.message}")
    }
  }

  Feature("preserve registration and separate update flows") {
    Scenario("preserve new-user registration") {
      Given("a new user registration request")
      val state = new UserState(0, "initial-password")
      When("the Submit action registers the new user")
      val result = runAction(state, Map(
        "EMail" -> "new@example.test",
        "Password" -> "initial-password",
        "PasswordNew" -> "initial-password",
        "Name" -> "New User",
        "Address" -> "Example Address",
        "City" -> "Example City",
        "Postal" -> "12345"), addressConfirm = false)

      Then("the registration update is recorded")
      assert(result.updateCalls == 1,
        s"expected one update call but recorded ${result.updateCalls}")
      And("the initial password is retained")
      assert(result.storedPassword == "initial-password",
        s"expected initial-password but stored password was ${result.storedPassword}")
      And("the new user is logged in")
      assert(result.loggedIn, "expected the new user to be logged in")
    }

    Scenario("preserve the separate current-password password mode") {
      Given("an authenticated user using the separate password mode")
      val state = new UserState(42)
      When("the password action changes the password")
      val result = runAction(state, Map(
        "EMail" -> "user@example.test",
        "Password" -> oldPassword,
        "PasswordNew" -> newPassword), addressConfirm = false,
        authenticated = true, mode = "password")

      Then("the stored password is changed")
      assert(result.storedPassword == newPassword,
        s"expected $newPassword but stored password was ${result.storedPassword}")
      And("the password mode reports a successful change")
      assert(result.message == "Password Changed",
        s"expected Password Changed but message was ${result.message}")
    }

    Scenario("retain the UpdateServlet authentication guard") {
      Given("the UpdateServlet source file")
      val relativePath = "serverApps/src/main/servlet/org/compiere/wstore/UpdateServlet.java"
      var directory = Paths.get("").toAbsolutePath()
      var sourcePath: Path = null
      while (directory != null && sourcePath == null) {
        val candidate = directory.resolve(relativePath)
        if (Files.exists(candidate))
          sourcePath = candidate
        directory = directory.getParent()
      }
      When("the authentication guard is inspected")
      Then("the UpdateServlet source file is found")
      assert(sourcePath != null, "UpdateServlet.java not found")
      val source = Files.readString(sourcePath, StandardCharsets.UTF_8)
      And("the authentication guard remains present")
      assert(source.contains(
        "if(wu == null || (wu.getAD_User_ID() == 0) || (!wu.isLoggedIn()))"),
        "UpdateServlet authentication guard was not preserved")
    }
  }
}
