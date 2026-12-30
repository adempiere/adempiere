/** ****************************************************************************
  * Product: ADempiere ERP & CRM Smart Business Solution                       *
  * Copyright (C) 2006-2026 ADempiere Foundation, All Rights Reserved.         *
  * This program is free software, you can redistribute it and/or modify it    *
  * under the terms version 2 of the GNU General Public License as published   *
  * by the Free Software Foundation. This program is distributed in the hope   *
  * that it will be useful, but WITHOUT ANY WARRANTY, without even the implied * *
  * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
  * See the GNU General Public License for more details.                       *
  * ****************************************************************************/

package org.adempiere.test

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}

import org.scalatest.featurespec.AnyFeatureSpec
import org.scalatest.GivenWhenThen

/**
  * Regression guard for the role/client session update order in the
  * HTML and mobile clients.
  *
  * `WMenu.doPost` (and the mobile `WLogin.doPost`) used to write the
  * request-supplied `#AD_Role_ID` / `#AD_Client_ID` into the session
  * context BEFORE `checkLogin` validated the user/role/client/org
  * combination. On failure the error page was shown, but the requested
  * values stayed in the session, and the next `WWindow` request was
  * authorized through `MRole.getDefault` with those values.
  *
  * The guard pins the post-fix state at source level, with no database
  * (servlet/session behaviour is not exercised here; the servlet sources
  * compile via adempiereJavaSources, but driving doPost needs a servlet
  * container and a database):
  * - `doPost` parses the request into locals only and never writes
  *   `#AD_Role_ID` / `#AD_Client_ID` to the session;
  * - `checkLogin` writes those values only after the membership SQL
  *   succeeds and before `loadPreferences` (which requires them);
  * - a failed `checkLogin` invalidates the HTTP session;
  * - `Login.getClients` refuses to write a role the user does not hold
  *   (the AJAX `WFieldUpdate` / `LoginDynUpdate` sibling path).
  */
class ValidateWMenuRoleCheckOrder extends AnyFeatureSpec with GivenWhenThen {

  private val wMenuPath =
    "serverApps/src/main/servlet/org/compiere/www/WMenu.java"
  private val mobileWLoginPath =
    "org.compiere.mobile/WEB-INF/src/org/compiere/mobile/WLogin.java"
  private val loginPath = "base/src/org/compiere/util/Login.java"

  /** The forked test JVM may start from any working directory (repo root
   * or subproject), so resolve the sources relative to the repo root. */
  private def repoRoot(): java.nio.file.Path = {
    var dir = Paths.get("").toAbsolutePath()
    while (dir != null) {
      if (Files.exists(dir.resolve(wMenuPath)) &&
          Files.exists(dir.resolve(mobileWLoginPath)) &&
          Files.exists(dir.resolve(loginPath)))
        return dir
      dir = dir.getParent()
    }
    fail("repo root containing " + wMenuPath + " not found")
  }

  private def readSource(path: String): String =
    Files.readString(repoRoot().resolve(path), StandardCharsets.UTF_8)

  private val wMenu: String = readSource(wMenuPath)
  private val mobileWLogin: String = readSource(mobileWLoginPath)
  private val login: String = readSource(loginPath)

  /** Text from startMarker (inclusive) up to endMarker (exclusive). */
  private def regionOf(source: String, startMarker: String, endMarker: String, label: String): String = {
    val start = source.indexOf(startMarker)
    assert(start >= 0, startMarker + " not found in " + label)
    val end = source.indexOf(endMarker, start + 1)
    assert(end >= 0, endMarker + " not found after " + startMarker + " in " + label)
    source.substring(start, end)
  }

  private def assertContains(region: String, needle: String, label: String): Unit =
    assert(region.indexOf(needle) >= 0, label + " must contain: " + needle)

  private def assertAbsent(region: String, needle: String, label: String): Unit =
    assert(region.indexOf(needle) < 0, label + " must not contain: " + needle)

  private def assertBefore(region: String, first: String, second: String, label: String): Unit = {
    val firstIndex = region.indexOf(first)
    val secondIndex = region.indexOf(second)
    assert(firstIndex >= 0, label + " must contain: " + first)
    assert(secondIndex >= 0, label + " must contain: " + second)
    assert(firstIndex < secondIndex,
      label + " must place '" + first + "' before '" + second + "'")
  }

  /** Slice of a doPost region from its `if (...loginInfo == null)` failure
   * branch onward, so first-match assertions compare only that branch
   * (the earlier ParameterMissing catch also emits an error page). */
  private def failureBranch(region: String, nullCheck: String, label: String): String = {
    val start = region.indexOf(nullCheck)
    assert(start >= 0, label + " must contain the failure branch: " + nullCheck)
    region.substring(start)
  }

  private val wMenuDoPost: String = regionOf(wMenu,
    "public void doPost(HttpServletRequest request, HttpServletResponse response)",
    "}   //  doPost", "WMenu")
  private val wMenuCheckLogin: String = regionOf(wMenu,
    "private String checkLogin", "}   //  checkLogin", "WMenu")
  private val mobileDoPost: String = regionOf(mobileWLogin,
    "public void doPost(HttpServletRequest request, HttpServletResponse response)",
    "}\t//\tdoPost", "mobile WLogin")
  private val mobileCheckLogin: String = regionOf(mobileWLogin,
    "private String checkLogin", "}   //  checkLogin", "mobile WLogin")
  private val getClients: String = regionOf(login,
    "public KeyNamePair[] getClients", "}   //  getClients", "Login")

  Feature("WMenu validates the requested role/client before writing the session") {

    Scenario("doPost writes no role or client to the session before checkLogin") {
      Given("the WMenu.doPost source")
      Then("it never writes #AD_Role_ID or #AD_Client_ID to the session")
      assertAbsent(wMenuDoPost, "Env.setContext(webSessionContext.ctx, \"#AD_Role_ID\"", "WMenu.doPost")
      assertAbsent(wMenuDoPost, "Env.setContext(webSessionContext.ctx, \"#AD_Client_ID\"", "WMenu.doPost")
      And("it parses the request and calls checkLogin")
      assertContains(wMenuDoPost, "Integer.parseInt(role)", "WMenu.doPost")
      assertContains(wMenuDoPost, "webSessionContext.loginInfo = checkLogin (", "WMenu.doPost")
    }

    Scenario("a rejected role ends the session instead of keeping the requested values") {
      Given("the WMenu.doPost failure branch")
      val branch = failureBranch(wMenuDoPost, "if (webSessionContext.loginInfo == null)", "WMenu.doPost")
      Then("the session is invalidated before the error page")
      assertBefore(branch, "request.getSession().invalidate()", "createErrorPage", "WMenu.doPost failure branch")
      And("the RoleInconsistent message is resolved before invalidation")
      assertBefore(branch, "Msg.getMsg(webSessionContext.ctx, \"RoleInconsistent\")",
        "request.getSession().invalidate()", "WMenu.doPost failure branch")
      And("the checkLogin call precedes the failure branch")
      assertBefore(wMenuDoPost, "webSessionContext.loginInfo = checkLogin (",
        "if (webSessionContext.loginInfo == null)", "WMenu.doPost")
    }

    Scenario("checkLogin writes the session only after the membership check succeeds") {
      Given("the WMenu.checkLogin source")
      Then("role and client are written after the null check and before loadPreferences")
      assertBefore(wMenuCheckLogin, "if (loginInfo == null)",
        "Env.setContext(ctx, \"#AD_Role_ID\", roleId)", "WMenu.checkLogin")
      assertBefore(wMenuCheckLogin, "Env.setContext(ctx, \"#AD_Role_ID\", roleId)",
        "login.loadPreferences", "WMenu.checkLogin")
      assertBefore(wMenuCheckLogin, "if (loginInfo == null)",
        "Env.setContext(ctx, \"#AD_Client_ID\", clientId)", "WMenu.checkLogin")
      And("the membership SQL is preserved")
      assertContains(wMenuCheckLogin, "userRoles.AD_User_ID = AD_User.AD_User_ID", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "userRoles.IsActive = 'Y'", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "roleOrgAccess.IsActive = 'Y'", "WMenu.checkLogin")
    }
  }

  Feature("Mobile WLogin validates the requested role/client before writing the session") {

    Scenario("doPost writes no role or client to the session before checkLogin") {
      Given("the mobile WLogin.doPost source")
      Then("it never writes #AD_Role_ID or #AD_Client_ID to the session")
      assertAbsent(mobileDoPost, "Env.setContext(wsc.ctx, \"#AD_Role_ID\"", "mobile WLogin.doPost")
      assertAbsent(mobileDoPost, "Env.setContext(wsc.ctx, \"#AD_Client_ID\"", "mobile WLogin.doPost")
      And("it parses the request and calls checkLogin")
      assertContains(mobileDoPost, "Integer.parseInt(role)", "mobile WLogin.doPost")
      assertContains(mobileDoPost, "wsc.loginInfo = checkLogin (", "mobile WLogin.doPost")
    }

    Scenario("a rejected role ends the session instead of keeping the requested values") {
      Given("the mobile WLogin.doPost failure branch")
      val branch = failureBranch(mobileDoPost, "if (wsc.loginInfo == null)", "mobile WLogin.doPost")
      Then("the session is invalidated before the error page")
      assertBefore(branch, "request.getSession().invalidate()", "createErrorPage", "mobile WLogin.doPost failure branch")
      And("the RoleInconsistent message is resolved before invalidation")
      assertBefore(branch, "Msg.getMsg(wsc.ctx, \"RoleInconsistent\")",
        "request.getSession().invalidate()", "mobile WLogin.doPost failure branch")
      And("the checkLogin call precedes the failure branch")
      assertBefore(mobileDoPost, "wsc.loginInfo = checkLogin (",
        "if (wsc.loginInfo == null)", "mobile WLogin.doPost")
    }

    Scenario("checkLogin writes the session only after the membership check succeeds") {
      Given("the mobile WLogin.checkLogin source")
      Then("role and client are written after the null check and before loadPreferences")
      assertBefore(mobileCheckLogin, "if (loginInfo == null)",
        "Env.setContext(ctx, \"#AD_Role_ID\", roleId)", "mobile WLogin.checkLogin")
      assertBefore(mobileCheckLogin, "Env.setContext(ctx, \"#AD_Role_ID\", roleId)",
        "login.loadPreferences", "mobile WLogin.checkLogin")
      assertBefore(mobileCheckLogin, "if (loginInfo == null)",
        "Env.setContext(ctx, \"#AD_Client_ID\", clientId)", "mobile WLogin.checkLogin")
      And("the membership SQL is preserved")
      assertContains(mobileCheckLogin, "userRoles.AD_User_ID = AD_User.AD_User_ID", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "userRoles.IsActive = 'Y'", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "roleOrgAccess.IsActive = 'Y'", "mobile WLogin.checkLogin")
    }
  }

  Feature("Login.getClients refuses a role the user does not hold") {

    Scenario("the user-has-role guard runs before any session role write") {
      Given("the Login.getClients source")
      Then("it checks active AD_User_Roles membership")
      assertContains(getClients, "\"AD_User_Roles\"", "Login.getClients")
      assertContains(getClients, "currentUserId > 0", "Login.getClients")
      And("the guard precedes the first #AD_Role_ID session write")
      assertBefore(getClients, "return new KeyNamePair[0]",
        "Env.setContext(m_ctx, \"#AD_Role_ID\", role.getKey())", "Login.getClients")
    }
  }

  Feature("checkLogin validates the combination with Query and EXISTS inside Trx.run") {

    Scenario("WMenu.checkLogin uses EXISTS predicates and builds the display from POs") {
      Given("the WMenu.checkLogin source")
      Then("the validation runs inside Trx.run and fails closed")
      assertContains(wMenuCheckLogin, "Trx.run(transactionName ->", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "catch (Exception e)", "WMenu.checkLogin")
      And("the user, role, client and organization predicates are EXISTS checks")
      assertContains(wMenuCheckLogin, "EXISTS (SELECT 1 FROM AD_User_Roles userRoles", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "INNER JOIN AD_Role accessRole ON (accessRole.AD_Role_ID = userRoles.AD_Role_ID", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "accessRole.IsActive = 'Y'", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "userRoles.AD_User_ID = AD_User.AD_User_ID", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "userRoles.IsActive = 'Y'", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "roleOrgAccess.IsActive = 'Y'", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "EXISTS (SELECT 1 FROM AD_Client client", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "EXISTS (SELECT 1 FROM AD_Org organization", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "(organization.AD_Client_ID = 0 OR organization.AD_Client_ID = ?)", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "AD_Role_OrgAccess", "WMenu.checkLogin")
      And("the parameters are bound in user, role, client, role, organization, client, role order")
      assertContains(wMenuCheckLogin, ".setParameters(userId, roleId, clientId, roleId, organizationId, clientId, roleId)", "WMenu.checkLogin")
      And("only active records are validated")
      assertContains(wMenuCheckLogin, ".setOnlyActiveRecords(true)", "WMenu.checkLogin")
      And("the display is built from POs loaded on the same transaction")
      assertContains(wMenuCheckLogin, "DB.getSQLValueString(transactionName, \"SELECT USER FROM DUAL\")", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, "Util.initCap(databaseUser)", "WMenu.checkLogin")
      assertContains(wMenuCheckLogin, ".first();", "WMenu.checkLogin")
      And("the raw join query is gone")
      assertAbsent(wMenuCheckLogin, "DB.prepareStatement", "WMenu.checkLogin")
      assertAbsent(wMenuCheckLogin, "FROM AD_User u, AD_Client c", "WMenu.checkLogin")
      And("the session context is updated only after a valid combination")
      assertBefore(wMenuCheckLogin, "if (loginInfo == null)",
        "Env.setContext(ctx, \"#AD_Role_ID\", roleId)", "WMenu.checkLogin")
    }

    Scenario("mobile WLogin.checkLogin uses EXISTS predicates and builds the display from POs") {
      Given("the mobile WLogin.checkLogin source")
      Then("the validation runs inside Trx.run and fails closed")
      assertContains(mobileCheckLogin, "Trx.run(transactionName ->", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "catch (Exception e)", "mobile WLogin.checkLogin")
      And("the user, role, client and organization predicates are EXISTS checks")
      assertContains(mobileCheckLogin, "EXISTS (SELECT 1 FROM AD_User_Roles userRoles", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "INNER JOIN AD_Role accessRole ON (accessRole.AD_Role_ID = userRoles.AD_Role_ID", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "accessRole.IsActive = 'Y'", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "userRoles.AD_User_ID = AD_User.AD_User_ID", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "userRoles.IsActive = 'Y'", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "roleOrgAccess.IsActive = 'Y'", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "EXISTS (SELECT 1 FROM AD_Client client", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "EXISTS (SELECT 1 FROM AD_Org organization", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "(organization.AD_Client_ID = 0 OR organization.AD_Client_ID = ?)", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "AD_Role_OrgAccess", "mobile WLogin.checkLogin")
      And("the parameters are bound in user, role, client, role, organization, client, role order")
      assertContains(mobileCheckLogin, ".setParameters(userId, roleId, clientId, roleId, organizationId, clientId, roleId)", "mobile WLogin.checkLogin")
      And("only active records are validated")
      assertContains(mobileCheckLogin, ".setOnlyActiveRecords(true)", "mobile WLogin.checkLogin")
      And("the display is built from POs loaded on the same transaction")
      assertContains(mobileCheckLogin, "DB.getSQLValueString(transactionName, \"SELECT USER FROM DUAL\")", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, "Util.initCap(databaseUser)", "mobile WLogin.checkLogin")
      assertContains(mobileCheckLogin, ".first();", "mobile WLogin.checkLogin")
      And("the raw join query is gone")
      assertAbsent(mobileCheckLogin, "DB.prepareStatement", "mobile WLogin.checkLogin")
      assertAbsent(mobileCheckLogin, "FROM AD_User u, AD_Client c", "mobile WLogin.checkLogin")
      And("the session context is updated only after a valid combination")
      assertBefore(mobileCheckLogin, "if (loginInfo == null)",
        "Env.setContext(ctx, \"#AD_Role_ID\", roleId)", "mobile WLogin.checkLogin")
    }

  }
}
