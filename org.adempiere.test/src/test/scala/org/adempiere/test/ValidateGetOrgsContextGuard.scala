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
  * Regression guard for the session context update in `Login.getOrgs`
  * and for its callers in `WFieldUpdate`.
  *
  * `getOrgs` used to write the requested client into the session
  * context (`#AD_Client_ID`, `#AD_Client_Name`, `Ini.P_CLIENT`)
  * even when the query returned no organizations for that client,
  * so a client the role has no organization access to was still
  * recorded as the current client. `WFieldUpdate` also iterated
  * the result and read `orgs[0]` without checking that it was
  * non-null and non-empty, so an empty result broke the
  * organization/warehouse population instead of leaving the
  * session untouched.
  *
  * The guard pins the post-fix state at source level, with no
  * database (servlet/session behaviour is not exercised here):
  * - `Login.getOrgs` writes the client to the session only when
  *   the collected organization list is non-empty; a failed
  *   query still returns `null`, an empty result returns an
  *   empty array;
  * - `WFieldUpdate` checks `orgs` for null and length before
  *   iterating over it and before reading `orgs[0]` in both
  *   `reply_Login2_Role` and `reply_Login2_Client`.
  */
class ValidateGetOrgsContextGuard extends AnyFeatureSpec with GivenWhenThen {

  private val loginPath = "base/src/org/compiere/util/Login.java"
  private val wFieldUpdatePath =
    "serverApps/src/main/servlet/org/compiere/www/WFieldUpdate.java"

  /** The forked test JVM may start from any working directory (repo root
   * or subproject), so resolve the sources relative to the repo root. */
  private def repoRoot(): java.nio.file.Path = {
    var dir = Paths.get("").toAbsolutePath()
    while (dir != null) {
      if (Files.exists(dir.resolve(loginPath)) &&
          Files.exists(dir.resolve(wFieldUpdatePath)))
        return dir
      dir = dir.getParent()
    }
    fail("repo root containing " + loginPath + " not found")
  }

  private def readSource(path: String): String =
    Files.readString(repoRoot().resolve(path), StandardCharsets.UTF_8)

  private val login: String = readSource(loginPath)
  private val wFieldUpdate: String = readSource(wFieldUpdatePath)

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

  /** Every occurrence of `needle` in `region` must follow `guard`. */
  private def assertGuardBeforeAll(region: String, guard: String, needle: String, label: String): Unit = {
    val guardIndex = region.indexOf(guard)
    assert(guardIndex >= 0, label + " must contain the guard: " + guard)
    var index = region.indexOf(needle)
    assert(index >= 0, label + " must contain: " + needle)
    while (index >= 0) {
      assert(guardIndex < index,
        label + " must place the guard '" + guard + "' before every '" + needle + "'")
      index = region.indexOf(needle, index + 1)
    }
  }

  private val getOrgs: String = regionOf(login,
    "public KeyNamePair[] getOrgs", "}   //  getOrgs", "Login")
  private val replyLogin2Role: String = regionOf(wFieldUpdate,
    "private static void reply_Login2_Role", "}   //  reply_Login2_Role", "WFieldUpdate")
  private val replyLogin2Client: String = regionOf(wFieldUpdate,
    "private static void reply_Login2_Client", "}   //  reply_Login2_Client", "WFieldUpdate")

  Feature("Login.getOrgs writes the client only when organizations were found") {

    Scenario("the client context writes are inside the non-empty list guard") {
      Given("the Login.getOrgs source")
      val guard = "if (!list.isEmpty())"
      Then("it guards the client writes on a non-empty organization list")
      assertContains(getOrgs, guard, "Login.getOrgs")
      And("the guard precedes each client context write")
      assertBefore(getOrgs, guard,
        "Env.setContext(m_ctx, \"#AD_Client_ID\", client.getKey())", "Login.getOrgs")
      assertBefore(getOrgs, guard,
        "Env.setContext(m_ctx, \"#AD_Client_Name\", client.getName())", "Login.getOrgs")
      assertBefore(getOrgs, guard,
        "Ini.setProperty(Ini.P_CLIENT, client.getName())", "Login.getOrgs")
      And("no client context write appears before the guard")
      val beforeGuard = getOrgs.substring(0, getOrgs.indexOf(guard))
      assertAbsent(beforeGuard,
        "Env.setContext(m_ctx, \"#AD_Client_ID\", client.getKey())", "Login.getOrgs before guard")
      assertAbsent(beforeGuard,
        "Env.setContext(m_ctx, \"#AD_Client_Name\", client.getName())", "Login.getOrgs before guard")
      assertAbsent(beforeGuard,
        "Ini.setProperty(Ini.P_CLIENT, client.getName())", "Login.getOrgs before guard")
    }

    Scenario("a failed query still returns null before the guard") {
      Given("the Login.getOrgs source")
      Then("the query failure return precedes the non-empty guard")
      assertBefore(getOrgs, "if (tryRole.isFailure())",
        "if (!list.isEmpty())", "Login.getOrgs")
      And("the failure branch returns null")
      assertContains(getOrgs, "if (tryRole.isFailure())\n\t\t\treturn null;",
        "Login.getOrgs")
    }
  }

  Feature("WFieldUpdate guards the getOrgs result before use") {

    Scenario("reply_Login2_Role checks orgs before iterating and before orgs[0]") {
      Given("the WFieldUpdate.reply_Login2_Role source")
      val guard = "orgs != null && orgs.length > 0"
      Then("it guards orgs for null and length")
      assertContains(replyLogin2Role, guard, "WFieldUpdate.reply_Login2_Role")
      And("the guard precedes the organization iteration and every orgs[0] read")
      assertGuardBeforeAll(replyLogin2Role, guard,
        "for (int i = 0; i < orgs.length; i++)", "WFieldUpdate.reply_Login2_Role")
      assertGuardBeforeAll(replyLogin2Role, guard, "orgs[0]", "WFieldUpdate.reply_Login2_Role")
    }

    Scenario("reply_Login2_Client checks orgs before iterating and before orgs[0]") {
      Given("the WFieldUpdate.reply_Login2_Client source")
      val guard = "orgs != null && orgs.length > 0"
      Then("it guards orgs for null and length")
      assertContains(replyLogin2Client, guard, "WFieldUpdate.reply_Login2_Client")
      And("the guard precedes the organization iteration and every orgs[0] read")
      assertGuardBeforeAll(replyLogin2Client, guard,
        "for (int i = 0; i < orgs.length; i++)", "WFieldUpdate.reply_Login2_Client")
      assertGuardBeforeAll(replyLogin2Client, guard, "orgs[0]", "WFieldUpdate.reply_Login2_Client")
    }
  }
}
