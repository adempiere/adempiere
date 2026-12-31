/** ****************************************************************************
  * Product: ADempiere ERP & CRM Smart Business Solution                       *
  * This program is free software; you can redistribute it and/or modify it    *
  * under the terms version 2 of the GNU General Public License as published   *
  * by the Free Software Foundation. This program is distributed in the hope   *
  * that it will be useful, but WITHOUT ANY WARRANTY, without even the implied * *
  * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
  * See the GNU General Public License for more details.                       *
  * You should have received a copy of the GNU General Public License along    *
  * with this program; if not, write to the Free Software Foundation, Inc.,    *
  * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                     *
  * For the text or an alternative of this public license, you may reach us    *
  * ComPiere, Inc., 2620 Augustine Dr. #245, Santa Clara, CA 95054, USA        *
  * or via info@compiere.org or http://www.compiere.org/license.html           *
  ****************************************************************************/

package org.eevolution.test

import org.compiere.util.{DB, Env, Login}
import org.scalatest.GivenWhenThen
import org.scalatest.featurespec.AnyFeatureSpec

/**
  * DB-backed regression test for
  * `Login.isRoleClientOrgAccessValid`.
  *
  * Synthetic fixture rows (one AD_User, one AD_Client, one AD_Org in
  * that client, one AD_Role, AD_User_Roles and AD_Role_OrgAccess rows)
  * are inserted with unique IDs, the validator is exercised against the
  * valid combination and against each single invalidation, and every
  * fixture row is removed in a finally block.
  */
class ValidateRoleClientOrgAccessValidator extends AnyFeatureSpec
  with AdempiereTestCase with GivenWhenThen {

  private def nextId(table: String, column: String): Int =
    DB.getSQLValue(null, s"SELECT COALESCE(MAX($column), 0) + 1 FROM $table")

  private def valid(ctx: => java.util.Properties,
                    userId: Int, roleId: Int, clientId: Int, orgId: Int): Boolean =
    Login.isRoleClientOrgAccessValid(ctx, userId, roleId, clientId, orgId, null)

  Feature("Login.isRoleClientOrgAccessValid accepts only the assigned, active combination") {

    Scenario("valid combination passes and each invalidation fails") {
      Given("synthetic fixture rows for a user, client, org and role")
      val userId = nextId("AD_User", "AD_User_ID")
      val clientId = nextId("AD_Client", "AD_Client_ID")
      val orgId = nextId("AD_Org", "AD_Org_ID")
      val roleId = nextId("AD_Role", "AD_Role_ID")
      val now = DB.getCurrentTimeFromDatabase()
      val ctx = Env.getCtx
      try {
        assert(DB.executeUpdateEx(
          "INSERT INTO AD_Client (AD_Client_ID, AD_Org_ID, IsActive, Created, CreatedBy, Updated, UpdatedBy, Value, Name, Uuid) " +
            "VALUES (?, 0, 'Y', ?, 100, ?, 100, ?, ?, ?)",
          Array[Object](Integer.valueOf(clientId), now, now, "RoleCheckTestClient", "Role Check Test Client", DB.getUUID(null)), null) == 1)
        assert(DB.executeUpdateEx(
          "INSERT INTO AD_Org (AD_Org_ID, AD_Client_ID, IsActive, Created, CreatedBy, Updated, UpdatedBy, Value, Name, IsSummary, Uuid) " +
            "VALUES (?, ?, 'Y', ?, 100, ?, 100, ?, ?, 'N', ?)",
          Array[Object](Integer.valueOf(orgId), Integer.valueOf(clientId), now, now, "RoleCheckTestOrg", "Role Check Test Org", DB.getUUID(null)), null) == 1)
        assert(DB.executeUpdateEx(
          "INSERT INTO AD_Role (AD_Role_ID, AD_Client_ID, AD_Org_ID, IsActive, Created, CreatedBy, Updated, UpdatedBy, Name, Uuid) " +
            "VALUES (?, ?, 0, 'Y', ?, 100, ?, 100, ?, ?)",
          Array[Object](Integer.valueOf(roleId), Integer.valueOf(clientId), now, now, "Role Check Test Role", DB.getUUID(null)), null) == 1)
        assert(DB.executeUpdateEx(
          "INSERT INTO AD_User (AD_User_ID, AD_Client_ID, AD_Org_ID, IsActive, Created, CreatedBy, Updated, UpdatedBy, Name, Value, Uuid) " +
            "VALUES (?, ?, ?, 'Y', ?, 100, ?, 100, ?, ?, ?)",
          Array[Object](Integer.valueOf(userId), Integer.valueOf(clientId), Integer.valueOf(orgId), now, now,
            "Role Check Test User", "rolechecktestuser", DB.getUUID(null)), null) == 1)
        assert(DB.executeUpdateEx(
          "INSERT INTO AD_User_Roles (AD_User_ID, AD_Role_ID, AD_Client_ID, AD_Org_ID, IsActive, Created, CreatedBy, Updated, UpdatedBy, Uuid) " +
            "VALUES (?, ?, ?, ?, 'Y', ?, 100, ?, 100, ?)",
          Array[Object](Integer.valueOf(userId), Integer.valueOf(roleId), Integer.valueOf(clientId),
            Integer.valueOf(orgId), now, now, DB.getUUID(null)), null) == 1)
        // Two access rows: one granting the org, one granting the client.
        assert(DB.executeUpdateEx(
          "INSERT INTO AD_Role_OrgAccess (AD_Role_ID, AD_Org_ID, AD_Client_ID, IsActive, Created, CreatedBy, Updated, UpdatedBy, IsReadOnly, Uuid) " +
            "VALUES (?, ?, ?, 'Y', ?, 100, ?, 100, 'N', ?)",
          Array[Object](Integer.valueOf(roleId), Integer.valueOf(orgId), Integer.valueOf(clientId), now, now, DB.getUUID(null)), null) == 1)
        assert(DB.executeUpdateEx(
          "INSERT INTO AD_Role_OrgAccess (AD_Role_ID, AD_Org_ID, AD_Client_ID, IsActive, Created, CreatedBy, Updated, UpdatedBy, IsReadOnly, Uuid) " +
            "VALUES (?, 0, ?, 'Y', ?, 100, ?, 100, 'N', ?)",
          Array[Object](Integer.valueOf(roleId), Integer.valueOf(clientId), now, now, DB.getUUID(null)), null) == 1)

        When("the valid combination is checked")
        Then("the validator returns true")
        assert(valid(ctx, userId, roleId, clientId, orgId))

        And("an unknown user is checked")
        Then("the validator returns false")
        assert(!valid(ctx, nextId("AD_User", "AD_User_ID"), roleId, clientId, orgId))

        And("a role that is not assigned to the user is checked")
        Then("the validator returns false")
        assert(!valid(ctx, userId, nextId("AD_Role", "AD_Role_ID"), clientId, orgId))

        And("the role is deactivated")
        Then("the validator returns false")
        assert(DB.executeUpdateEx("UPDATE AD_Role SET IsActive = 'N' WHERE AD_Role_ID = ?",
          Array[Object](Integer.valueOf(roleId)), null) == 1)
        assert(!valid(ctx, userId, roleId, clientId, orgId))
        assert(DB.executeUpdateEx("UPDATE AD_Role SET IsActive = 'Y' WHERE AD_Role_ID = ?",
          Array[Object](Integer.valueOf(roleId)), null) == 1)

        And("the AD_User_Roles row is deactivated")
        Then("the validator returns false")
        assert(DB.executeUpdateEx("UPDATE AD_User_Roles SET IsActive = 'N' WHERE AD_User_ID = ? AND AD_Role_ID = ?",
          Array[Object](Integer.valueOf(userId), Integer.valueOf(roleId)), null) == 1)
        assert(!valid(ctx, userId, roleId, clientId, orgId))
        assert(DB.executeUpdateEx("UPDATE AD_User_Roles SET IsActive = 'Y' WHERE AD_User_ID = ? AND AD_Role_ID = ?",
          Array[Object](Integer.valueOf(userId), Integer.valueOf(roleId)), null) == 1)

        And("a wrong client is checked")
        Then("the validator returns false")
        assert(!valid(ctx, userId, roleId, nextId("AD_Client", "AD_Client_ID"), orgId))

        And("an organization not in the role access is checked")
        Then("the validator returns false")
        assert(!valid(ctx, userId, roleId, clientId, nextId("AD_Org", "AD_Org_ID")))

        And("the AD_Role_OrgAccess rows are deactivated")
        Then("the validator returns false")
        assert(DB.executeUpdateEx("UPDATE AD_Role_OrgAccess SET IsActive = 'N' WHERE AD_Role_ID = ?",
          Array[Object](Integer.valueOf(roleId)), null) == 2)
        assert(!valid(ctx, userId, roleId, clientId, orgId))
        assert(DB.executeUpdateEx("UPDATE AD_Role_OrgAccess SET IsActive = 'Y' WHERE AD_Role_ID = ?",
          Array[Object](Integer.valueOf(roleId)), null) == 2)

        And("the client is deactivated")
        Then("the validator returns false")
        assert(DB.executeUpdateEx("UPDATE AD_Client SET IsActive = 'N' WHERE AD_Client_ID = ?",
          Array[Object](Integer.valueOf(clientId)), null) == 1)
        assert(!valid(ctx, userId, roleId, clientId, orgId))
        assert(DB.executeUpdateEx("UPDATE AD_Client SET IsActive = 'Y' WHERE AD_Client_ID = ?",
          Array[Object](Integer.valueOf(clientId)), null) == 1)

        And("the organization is deactivated")
        Then("the validator returns false")
        assert(DB.executeUpdateEx("UPDATE AD_Org SET IsActive = 'N' WHERE AD_Org_ID = ?",
          Array[Object](Integer.valueOf(orgId)), null) == 1)
        assert(!valid(ctx, userId, roleId, clientId, orgId))
        assert(DB.executeUpdateEx("UPDATE AD_Org SET IsActive = 'Y' WHERE AD_Org_ID = ?",
          Array[Object](Integer.valueOf(orgId)), null) == 1)

        And("all fixture rows are restored")
        Then("the valid combination passes again")
        assert(valid(ctx, userId, roleId, clientId, orgId))
      } finally {
        try { DB.executeUpdateEx("DELETE FROM AD_User_Roles WHERE AD_User_ID = ? AND AD_Role_ID = ?",
          Array[Object](Integer.valueOf(userId), Integer.valueOf(roleId)), null) } catch { case _: Exception => }
        try { DB.executeUpdateEx("DELETE FROM AD_Role_OrgAccess WHERE AD_Role_ID = ?",
          Array[Object](Integer.valueOf(roleId)), null) } catch { case _: Exception => }
        try { DB.executeUpdateEx("DELETE FROM AD_User WHERE AD_User_ID = ?",
          Array[Object](Integer.valueOf(userId)), null) } catch { case _: Exception => }
        try { DB.executeUpdateEx("DELETE FROM AD_Role WHERE AD_Role_ID = ?",
          Array[Object](Integer.valueOf(roleId)), null) } catch { case _: Exception => }
        try { DB.executeUpdateEx("DELETE FROM AD_Org WHERE AD_Org_ID = ?",
          Array[Object](Integer.valueOf(orgId)), null) } catch { case _: Exception => }
        try { DB.executeUpdateEx("DELETE FROM AD_Client WHERE AD_Client_ID = ?",
          Array[Object](Integer.valueOf(clientId)), null) } catch { case _: Exception => }
      }
    }
  }
}
