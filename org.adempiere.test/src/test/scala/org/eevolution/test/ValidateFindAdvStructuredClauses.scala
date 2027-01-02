/** Copyright (C) 2003-2026, e-Evolution Consultants S.A. , http://www.e-evolution.com
  * This program is free software: you can redistribute it and/or modify
  * it under the terms of the GNU Affero General Public License as published by
  * the Free Software Foundation, either version 3 of the License, or
  * (at your option) any later version.
  * This program is distributed in the hope that it will be useful,
  * but WITHOUT ANY WARRANTY; without even the implied warranty of
  * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
  * GNU Affero General Public License for more details.
  * You should have received a copy of the GNU Affero General Public License
  * along with this program.  If not, see <http://www.gnu.org/licenses/>.
  * Email: victor.perez@e-evolution.com, http://www.e-evolution.com , http://github.com/e-Evolution
  * Created by victor.perez@e-evolution.com , www.e-evolution.com
  */

package org.eevolution.test

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}
import java.util.Properties
import java.util.function.Function

import org.compiere.model.{GridField, GridFieldVO, GridTab, GridTabVO, GridTable, MQuery}
import org.scalatest.GivenWhenThen
import org.scalatest.featurespec.AnyFeatureSpec

import scala.jdk.CollectionConverters._

/** The `FindAdv` handling of the `WWindow` servlets (HTML and mobile) must never feed request text to
  * `MQuery.addRestriction(String)`. A non-`FIND` `txtSQL` value produces no restriction at all, and the
  * structured `findField<N>` / `findOperator<N>` / `findValue<N>` / `findToValue<N>` / `findLogic<N>`
  * parameters are applied only when the field is one of the displayed fields of the current tab and the
  * operator is one of the fixed list, through the typed `addRestriction` / `addRangeRestriction`
  * overloads, so the values are bound instead of interpolated. Structured clauses always use AND;
  * invalid explicit advanced input is rejected by the servlets instead of running an empty query.
  *
  * The servlets cannot run without a container, so the parsing and validation live in `MQuery` and are
  * tested here directly; the source guards at the end pin that no servlet still adds the raw `txtSQL`
  * text or renders the free `txtSQL` textarea.
  */
class ValidateFindAdvStructuredClauses extends AnyFeatureSpec with GivenWhenThen {

  private val allowedColumns = java.util.Arrays.asList("Name", "Value", "DocumentNo", "Description")

  private def parameterLookup(params: Map[String, String]): Function[String, String] =
    new Function[String, String] {
      override def apply(name: String): String = params.getOrElse(name, null)
    }

  private def applyRequest(params: Map[String, String], upperCaseSimpleFind: Boolean = false): MQuery = {
    val query = new MQuery("C_BPartner")
    MQuery.applyFindAdvRequest(query, parameterLookup(params), allowedColumns, upperCaseSimpleFind)
    query
  }

  private def applyRequestWithColumns(params: Map[String, String], columns: java.util.Collection[String],
                                      upperCaseSimpleFind: Boolean = false): MQuery = {
    val query = new MQuery("C_BPartner")
    MQuery.applyFindAdvRequest(query, parameterLookup(params), columns, upperCaseSimpleFind)
    query
  }

  private def boundParameters(query: MQuery): Vector[AnyRef] =
    query.getBoundWhereClause(false).getParameters.asScala.toVector

  /** Build a GridTab with only the fields needed by validateQuery, without a DB connection. */
  private def validationTab(columns: String*): GridTab = {
    val constructor = classOf[GridTabVO].getDeclaredConstructor(classOf[Properties], classOf[Int])
    constructor.setAccessible(true)
    val vo = constructor.newInstance(new Properties(), Int.box(0))
    vo.TableName = "C_Order"
    val tab = new GridTab(vo, null)
    val fieldsField = classOf[GridTable].getDeclaredField("m_fields")
    fieldsField.setAccessible(true)
    val fields = fieldsField.get(tab.getMTable).asInstanceOf[java.util.ArrayList[GridField]]
    columns.foreach { column =>
      val fieldVO = GridFieldVO.createStdField(new Properties(), 0, 0, 0, 0, false, true, true)
      fieldVO.ColumnName = column
      fieldVO.displayType = 0
      fieldVO.AD_Reference_Value_ID = 0
      fields.add(new GridField(fieldVO))
    }
    tab
  }

  private def validate(tab: GridTab, query: MQuery): String = {
    val method = classOf[GridTab].getDeclaredMethod("validateQuery", classOf[MQuery])
    method.setAccessible(true)
    method.invoke(tab, query).asInstanceOf[String]
  }

  /** Model the servlet boundary: only a valid, active query may be executed. */
  private def requestQuery(params: Map[String, String]): Option[MQuery] = {
    val query = new MQuery("C_BPartner")
    try {
      MQuery.applyFindAdvRequest(query, parameterLookup(params), allowedColumns, false)
      if (query.isActive) Some(query) else None
    } catch {
      case _: IllegalArgumentException => None
    }
  }

  Feature("A non-FIND txtSQL value produces no restriction") {

    Scenario("a free-SQL txtSQL payload is ignored entirely") {
      Given("txtSQL carrying a stacked statement, with no structured clauses")
      val query = applyRequest(Map(
        "txtSQL" -> "1=1)); update AD_User set Password='x'; select * from AD_User; --"))
      Then("no restriction is added, so nothing can reach the WHERE clause")
      assert(query.getRestrictionCount == 0, query.getWhereClause(true))
      assert(!query.isActive)
      assert(query.getBoundWhereClause(false).getSql == "")
      assert(boundParameters(query).isEmpty)
    }

    Scenario("a free-SQL txtSQL value does not accompany structured clauses") {
      Given("a hostile txtSQL and one valid structured clause")
      val payload = "x' OR '1'='1"
      val query = applyRequest(Map(
        "txtSQL" -> "1=1 OR 1=1",
        "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> payload))
      Then("only the structured clause is applied, with the value bound, not interpolated")
      assert(query.getRestrictionCount == 1)
      assert(query.getColumnName(0) == "Name")
      assert(query.getOperator(0) == MQuery.LIKE)
      val bound = query.getBoundWhereClause(false)
      assert(bound.getSql.contains("?"), bound.getSql)
      assert(!bound.getSql.contains(payload), bound.getSql)
      assert(boundParameters(query) == Vector(payload))
    }
  }

  Feature("Invalid explicit advanced input is rejected") {

    Scenario("invalid structured clauses are rejected") {
      intercept[IllegalArgumentException] {
        applyRequest(Map(
          "findField0" -> "Name", "findOperator0" -> "REGEXP", "findValue0" -> ".*",
          "findField1" -> "NotAField", "findOperator1" -> "=", "findValue1" -> "x",
          "findField2" -> "Name", "findOperator2" -> "LIKE"))
      }
    }

    Scenario("a valid Name clause plus an incomplete BETWEEN clause is rejected") {
      val query = requestQuery(Map(
        "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> "Acme%",
        "findField1" -> "DocumentNo", "findOperator1" -> "BETWEEN", "findValue1" -> "100"))
      assert(query.isEmpty, "the incomplete BETWEEN clause must not execute a Name-only query")
    }
  }

  Feature("Structured clauses are validated against the tab fields and the operator list") {

    Scenario("a field that is not a displayed tab field is rejected") {
      intercept[IllegalArgumentException] {
        applyRequest(Map(
          "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> "Acme%",
          "findField1" -> "Name; DROP TABLE C_BPartner", "findOperator1" -> "LIKE", "findValue1" -> "%",
          "findField2" -> "Value", "findOperator2" -> "=", "findValue2" -> "100"))
      }
    }

    Scenario("an operator outside the fixed list is rejected") {
      intercept[IllegalArgumentException] {
        applyRequest(Map(
          "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> "Acme%",
          "findField1" -> "Name", "findOperator1" -> "REGEXP", "findValue1" -> ".*",
          "findField2" -> "Value", "findOperator2" -> "NOT LIKE", "findValue2" -> "%"))
      }
    }

    Scenario("every operator of the form maps to its MQuery constant") {
      val expected = Map(
        "LIKE" -> MQuery.LIKE, "NOT LIKE" -> MQuery.NOT_LIKE, "=" -> MQuery.EQUAL,
        "!=" -> MQuery.NOT_EQUAL, ">" -> MQuery.GREATER, ">=" -> MQuery.GREATER_EQUAL,
        "<" -> MQuery.LESS, "<=" -> MQuery.LESS_EQUAL, "BETWEEN" -> MQuery.BETWEEN)
      expected.foreach { case (submitted, constant) =>
        assert(MQuery.findAdvOperator(submitted) == constant, submitted)
      }
      assert(MQuery.findAdvOperator(" LIKE ") == MQuery.LIKE)
      assert(MQuery.findAdvOperator(null) == null)
      assert(MQuery.findAdvOperator("") == null)
      assert(MQuery.findAdvOperator("IS NULL") == null)
    }
  }

  Feature("Valid structured clauses produce typed, bound restrictions") {

    Scenario("a LIKE clause binds its value") {
      val query = applyRequest(Map(
        "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> "Acme%"))
      assert(query.getRestrictionCount == 1)
      assert(query.getColumnName(0) == "Name")
      assert(query.getOperator(0) == MQuery.LIKE)
      val bound = query.getBoundWhereClause(false)
      assert(bound.getSql.contains("Name") && bound.getSql.contains("?"), bound.getSql)
      assert(!bound.getSql.contains("Acme%"), bound.getSql)
      assert(boundParameters(query) == Vector("Acme%"))
    }

    Scenario("findLogic OR cannot detach role and tenant predicates") {
      val query = applyRequest(Map(
        "findField0" -> "Value", "findOperator0" -> "=", "findValue0" -> "100",
        "findField1" -> "Name", "findOperator1" -> "LIKE", "findValue1" -> "%Acme%", "findLogic1" -> "OR",
        "findField2" -> "DocumentNo", "findOperator2" -> "BETWEEN", "findValue2" -> "100", "findToValue2" -> "200",
        "findLogic2" -> "AND"))
      query.addRestriction("AD_Client_ID", MQuery.EQUAL, 11)
      query.addRestriction("AD_Org_ID", MQuery.EQUAL, 22)
      assert(query.getRestrictionCount == 5)
      assert(query.getOperator(2) == MQuery.BETWEEN)
      val bound = query.getBoundWhereClause(false)
      assert(bound.getSql == "(Value=? AND Name LIKE ? AND DocumentNo BETWEEN ? AND ? AND AD_Client_ID=? AND AD_Org_ID=?)", bound.getSql)
      assert(!bound.getSql.contains(" OR "), bound.getSql)
      assert(boundParameters(query) == Vector("100", "%Acme%", "100", "200", 11, 22))
    }

    Scenario("a BETWEEN without a to-value and a clause without a value are rejected") {
      intercept[IllegalArgumentException] {
        applyRequest(Map(
          "findField0" -> "DocumentNo", "findOperator0" -> "BETWEEN", "findValue0" -> "100"))
      }
      intercept[IllegalArgumentException] {
        applyRequest(Map("findField0" -> "Name", "findOperator0" -> "LIKE"))
      }
    }

    Scenario("parsing stops at the first missing clause index") {
      val query = applyRequest(Map(
        "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> "Acme%",
        "findField2" -> "Value", "findOperator2" -> "=", "findValue2" -> "100"))
      assert(query.getRestrictionCount == 1)
      assert(query.getColumnName(0) == "Name")
    }

    Scenario("malformed logic defaults to AND and never throws") {
      val query = applyRequest(Map(
        "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> "%",
        "findField1" -> "Value", "findOperator1" -> "=", "findValue1" -> "100",
        "findLogic1" -> "XOR; DROP TABLE C_BPartner"))
      assert(query.getRestrictionCount == 2)
      assert(!query.getBoundWhereClause(false).getSql.contains(" OR "), query.getBoundWhereClause(false).getSql)
    }

    Scenario("quote-only and unbalanced values are safe typed values, never raw SQL") {
      val quoteOnly = applyRequest(Map(
        "findField0" -> "Name", "findOperator0" -> "=", "findValue0" -> "''"))
      assert(quoteOnly.getRestrictionCount == 1)
      assert(quoteOnly.getColumnName(0) == "Name")
      assert(quoteOnly.getOperator(0) == MQuery.EQUAL)
      val quoteBound = quoteOnly.getBoundWhereClause(false)
      assert(quoteBound.getSql.contains("?"), quoteBound.getSql)
      assert(!quoteBound.getSql.contains("''"), quoteBound.getSql)
      assert(boundParameters(quoteOnly) == Vector("''"))

      val unbalanced = applyRequest(Map(
        "findField0" -> "Name", "findOperator0" -> "=", "findValue0" -> "'Acme"))
      assert(unbalanced.getRestrictionCount == 1)
      assert(boundParameters(unbalanced) == Vector("'Acme"))
      assert(unbalanced.getBoundWhereClause(false).getSql.contains("?"))
    }
  }

  Feature("FindAdv restrictions preserve their selected column during GridTab validation") {

    Scenario("a single structured C_DocTypeTarget_ID clause is not rewritten") {
      val tab = validationTab("C_DocTypeTarget_ID", "C_DocType_ID")
      val query = new MQuery("C_Order")
      MQuery.applyFindAdvRequest(query, parameterLookup(Map(
        "findField0" -> "C_DocTypeTarget_ID", "findOperator0" -> "=", "findValue0" -> "1")),
        java.util.Arrays.asList("C_DocTypeTarget_ID", "C_DocType_ID"), false)
      assert(query.getRestrictionCount == 1)
      val where = validate(tab, query)
      assert(query.getColumnName(0) == "C_DocTypeTarget_ID", where)
      assert(where == "(C_DocTypeTarget_ID='1')", where)
    }

    Scenario("ordinary zoom synonyms retain their existing GridTab rewrite") {
      val tab = validationTab("C_DocTypeTarget_ID", "C_DocType_ID")
      val query = new MQuery("C_Order")
      query.addRestriction("C_DocTypeTarget_ID", MQuery.EQUAL, "1")
      val where = validate(tab, query)
      assert(query.getColumnName(0) == "C_DocType_ID", where)
      assert(where == "(C_DocType_ID='1')", where)
      assert(MQuery.getZoomColumnName("C_DocTypeTarget_ID") == "C_DocType_ID")
    }

    Scenario("multiple restrictions retain their existing early return") {
      val tab = validationTab("C_DocTypeTarget_ID", "C_DocType_ID", "Name")
      val query = new MQuery("C_Order")
      query.addRestriction("C_DocTypeTarget_ID", MQuery.EQUAL, "1")
      query.addRestriction("Name", MQuery.LIKE, "%Acme%")
      val where = validate(tab, query)
      assert(query.getColumnName(0) == "C_DocTypeTarget_ID", where)
      assert(query.getColumnName(1) == "Name", where)
      assert(where == "(C_DocTypeTarget_ID='1' AND Name LIKE '%Acme%')", where)
    }
  }

  Feature("The simple FIND search keeps its typed restrictions") {

    Scenario("the four fields produce typed restrictions on the plain columns") {
      val query = applyRequest(Map(
        "txtSQL" -> "FIND", "txtValue" -> "100", "txtDocumentNo" -> "100000",
        "txtName" -> "Acme", "txtDescription" -> "Widget"))
      assert(query.getRestrictionCount == 4)
      assert(query.getColumnName(0) == "Value" && query.getOperator(0) == MQuery.LIKE)
      assert(query.getColumnName(1) == "DocumentNo")
      assert(query.getColumnName(2) == "Name")
      assert(query.getColumnName(3) == "Description")
      assert(boundParameters(query) == Vector("100", "100000", "Acme", "Widget"))
    }

    Scenario("simple FIND escapes literal quotes and binds the original value") {
      val payload = "' OR 1=1 --"
      val query = applyRequest(Map("txtSQL" -> "FIND", "txtName" -> payload))
      assert(query.getRestrictionCount == 1)
      assert(query.getColumnName(0) == "Name")
      assert(query.getOperator(0) == MQuery.LIKE)

      val literal = query.getWhereClause(false)
      assert(literal == "(Name LIKE ''' OR 1=1 --')", literal)
      assert(!literal.contains("Name LIKE '' OR 1=1 --"), literal)

      val bound = query.getBoundWhereClause(false)
      assert(bound.getSql == "(Name LIKE ?)", bound.getSql)
      assert(boundParameters(query) == Vector(payload))
    }

    Scenario("two leading quotes stay escaped inside the simple FIND literal") {
      val payload = "'' OR 1=1 --"
      val query = applyRequest(Map("txtSQL" -> "FIND", "txtName" -> payload))
      assert(query.getRestrictionCount == 1)
      assert(query.getColumnName(0) == "Name")
      assert(query.getOperator(0) == MQuery.LIKE)

      // Five quotes precede OR: the opening literal quote plus both input quotes escaped.
      // The exact literal proves OR 1=1 remains inside that SQL string, not raw SQL.
      val literal = query.getWhereClause(false)
      assert(literal == "(Name LIKE ''''' OR 1=1 --')", literal)

      val bound = query.getBoundWhereClause(false)
      assert(bound.getSql == "(Name LIKE ?)", bound.getSql)
      assert(!bound.getSql.contains("OR 1=1"), bound.getSql)
      assert(boundParameters(query) == Vector(payload))
    }

    Scenario("the mobile variant uppercases the four fields with balanced UPPER()") {
      val query = applyRequest(Map(
        "txtSQL" -> "FIND", "txtValue" -> "100", "txtDocumentNo" -> "100000",
        "txtName" -> "acme", "txtDescription" -> "widget"), upperCaseSimpleFind = true)
      assert(query.getRestrictionCount == 4)
      assert(query.getColumnName(0) == "UPPER(Value)")
      assert(query.getColumnName(3) == "UPPER(Description)")
      assert(boundParameters(query) == Vector("%100%", "%100000%", "%ACME%", "%WIDGET%"))
      val literal = query.getWhereClause(false)
      assert(literal.contains("UPPER(Description)"), literal)
      assert(!literal.contains("(UPPER(Description"), literal)
    }

    Scenario("empty FIND fields are skipped, as before") {
      val query = applyRequest(Map("txtSQL" -> "FIND", "txtName" -> "Acme", "txtValue" -> ""))
      assert(query.getRestrictionCount == 1)
      assert(query.getColumnName(0) == "Name")

      val disallowedEmpty = applyRequestWithColumns(
        Map("txtSQL" -> "FIND", "txtName" -> ""), java.util.Arrays.asList("Value"))
      assert(disallowedEmpty.getRestrictionCount == 0)
      assert(!disallowedEmpty.isActive)
    }

    Scenario("simple FIND honors the displayed column allowlist for valid fields") {
      val params = Map("txtSQL" -> "FIND", "txtName" -> "Acme")
      val withName = applyRequestWithColumns(params, java.util.Arrays.asList("Name"))
      assert(withName.getRestrictionCount == 1)
      assert(withName.getColumnName(0) == "Name")
      assert(withName.getOperator(0) == MQuery.LIKE)
      assert(boundParameters(withName) == Vector("Acme"))

      val mobileWithName = applyRequestWithColumns(params, java.util.Arrays.asList("Name"), true)
      assert(mobileWithName.getRestrictionCount == 1)
      assert(mobileWithName.getColumnName(0) == "UPPER(Name)")
      assert(boundParameters(mobileWithName) == Vector("%ACME%"))
    }

    Scenario("a nonempty simple FIND value is rejected when its field is not displayed") {
      val params = Map("txtSQL" -> "FIND", "txtName" -> "Acme")
      intercept[IllegalArgumentException] {
        applyRequestWithColumns(params, java.util.Arrays.asList("Value"))
      }
      intercept[IllegalArgumentException] {
        applyRequestWithColumns(params, java.util.Arrays.asList("Value"), true)
      }
    }
  }

  private val anchor = "base/src/org/compiere/model/MQuery.java"

  private def repoRoot: java.nio.file.Path = {
    var dir = Paths.get("").toAbsolutePath()
    while (dir != null) {
      if (Files.exists(dir.resolve(anchor))) return dir
      dir = dir.getParent
    }
    fail(s"repository root containing $anchor was not found")
  }

  private def read(source: String): String =
    Files.readString(repoRoot.resolve(source), StandardCharsets.UTF_8)

  Feature("No servlet feeds request text to a raw restriction or renders the free SQL textarea") {

    val windows = List(
      "org.compiere.mobile/WEB-INF/src/org/compiere/mobile/WWindow.java",
      "serverApps/src/main/servlet/org/compiere/www/WWindow.java")
    val findAdvs = List(
      "org.compiere.mobile/WEB-INF/src/org/compiere/mobile/WFindAdv.java",
      "serverApps/src/main/servlet/org/compiere/www/WFindAdv.java")

    windows.foreach { source =>
      Scenario(s"$source never adds a raw restriction from request text") {
        val text = read(source)
        assert(!text.contains("addRestriction(strSQL)"), s"$source still adds strSQL raw")
        assert(!text.contains("addRestriction(txtSQL"), s"$source still adds txtSQL raw")
        assert(text.contains("applyFindAdvRequest"), s"$source does not use the validated helper")
        assert(text.contains("SC_BAD_REQUEST"), s"$source does not reject invalid FindAdv input")
        assert(text.contains("!query.isActive()"), s"$source does not guard an empty advanced query")
        assert(text.contains("catch (IllegalArgumentException"), s"$source does not reject invalid structured clauses")
      }
    }

    findAdvs.foreach { source =>
      Scenario(s"$source submits structured clauses, not a free SQL textarea") {
        val text = read(source)
        assert(!text.contains("txtSQL.value"), s"$source still builds SQL text in JavaScript")
        assert(!text.contains("setName(\"txtSQL\")"), s"$source still renders the txtSQL textarea")
        assert(text.contains("findField0"), s"$source does not submit structured clauses")
        assert(text.contains("findLogic"), s"$source does not submit clause logic")
        assert(!text.contains("orOption"), s"$source still offers OR logic")
      }
    }
  }
}
