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

import java.lang.reflect.{InvocationHandler, Proxy}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}
import java.sql.{PreparedStatement, ResultSet, SQLException, Timestamp}
import java.util.Properties
import java.util.function.Function

import org.compiere.model.{GridField, GridFieldVO, GridTab, GridTabVO, GridTable, MQuery}
import org.compiere.util.DisplayType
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

  private def parameterLookup(requestParameters: Map[String, String]): Function[String, String] =
    new Function[String, String] {
      override def apply(name: String): String = requestParameters.getOrElse(name, null)
    }

  private def applyRequest(requestParameters: Map[String, String], upperCaseSimpleFind: Boolean = false): MQuery = {
    val query = new MQuery("C_BPartner")
    MQuery.applyFindAdvRequest(query, parameterLookup(requestParameters), allowedColumns, upperCaseSimpleFind)
    query
  }

  private def applyRequestWithColumns(requestParameters: Map[String, String], columns: java.util.Collection[String],
                                      upperCaseSimpleFind: Boolean = false): MQuery = {
    val query = new MQuery("C_BPartner")
    MQuery.applyFindAdvRequest(query, parameterLookup(requestParameters), columns, upperCaseSimpleFind)
    query
  }

  /** Model the contiguous request produced when the UI removes one row and renumbers the rest. */
  private def removeAndRenumber(params: Map[String, String], removedIndex: Int): Map[String, String] = {
    val clauseParameter = "^(findField|findOperator|findValue|findToValue|findLogic)([0-9]+)$".r
    params.foldLeft(Map.empty[String, String]) { case (result, (name, value)) =>
      name match {
        case clauseParameter(prefix, index) =>
          val oldIndex = index.toInt
          if (oldIndex == removedIndex) result
          else {
            val newIndex = if (oldIndex > removedIndex) oldIndex - 1 else oldIndex
            result + ((prefix + newIndex) -> value)
          }
        case _ => result + (name -> value)
      }
    }
  }

  private def boundParameters(query: MQuery): Vector[AnyRef] =
    query.getBoundWhereClause(false).getParameters.asScala.toVector

  /** Build a GridTab with only the fields needed by validateQuery, without a DB connection. */
  private def validationTab(columns: String*): GridTab = {
    val constructor = classOf[GridTabVO].getDeclaredConstructor(classOf[Properties], classOf[Int])
    constructor.setAccessible(true)
    val vo = constructor.newInstance(new Properties(), Int.box(0))
    vo.TableName = "C_Order"
    vo.WhereClause = ""
    val tab = new GridTab(vo, null)
    val fieldsField = classOf[GridTable].getDeclaredField("m_fields")
    fieldsField.setAccessible(true)
    val fields = fieldsField.get(tab.getMTable).asInstanceOf[java.util.ArrayList[GridField]]
    columns.foreach { column =>
      val fieldVO = GridFieldVO.createStdField(new Properties(), 0, 0, 0, 0, false, true, true)
      fieldVO.ColumnName = column
      fieldVO.displayType = if (column.endsWith("_ID")) DisplayType.ID else 0
      fieldVO.AD_Reference_Value_ID = 0
      fields.add(new GridField(fieldVO))
    }
    tab
  }

  /** Build a tab with a displayed virtual Name and a hidden Value field. */
  private def virtualColumnTab(): GridTab = {
    val tab = validationTab()
    val fieldsField = classOf[GridTable].getDeclaredField("m_fields")
    fieldsField.setAccessible(true)
    val fields = fieldsField.get(tab.getMTable).asInstanceOf[java.util.ArrayList[GridField]]
    def addField(column: String, columnSQL: String, displayed: Boolean): Unit = {
      val fieldVO = GridFieldVO.createStdField(new Properties(), 0, 0, 0, 0, false, true, true)
      fieldVO.ColumnName = column
      fieldVO.ColumnSQL = columnSQL
      fieldVO.displayType = 0
      fieldVO.AD_Reference_Value_ID = 0
      fieldVO.IsDisplayed = displayed
      fields.add(new GridField(fieldVO))
    }
    addField("Name", "UPPER(Name)", true)
    addField("Value", "UPPER(Value)", false)
    tab
  }

  private def validate(tab: GridTab, query: MQuery): String = {
    val method = classOf[GridTab].getDeclaredMethod("validateQuery", classOf[MQuery])
    method.setAccessible(true)
    method.invoke(tab, query).asInstanceOf[String]
  }

  /** Capture the SQL and parameters handed to GridTable without opening a database connection. */
  private class CapturingGridTable extends GridTable(new Properties(), 0, "C_Order", 0, 0, false) {
    var capturedWhere: String = ""
    var capturedParameters: Vector[AnyRef] = Vector.empty

    override def isOpen(): Boolean = true
    override def getColumnCount(): Int = 0

    override def dataRequery(whereClause: String, onlyCurrentRows: Boolean, onlyCurrentDays: Int): Boolean = {
      capturedWhere = whereClause
      true
    }

    override def setSelectWhereClause(whereClause: String, onlyCurrentRows: Boolean, onlyCurrentDays: Int): Boolean = {
      capturedWhere = whereClause
      true
    }

    override def open(maxRows: Int): Boolean = {
      capturedWhere = getSelectWhereClause()
      true
    }

    private def captureParameter(index: Int, parameter: AnyRef): Unit = {
      if (index < capturedParameters.size)
        capturedParameters = capturedParameters.updated(index, parameter)
      else
        capturedParameters = capturedParameters :+ parameter
    }

    override def setParameterWHERE(index: Int, parameter: AnyRef): Unit = {
      captureParameter(index, parameter)
    }

    override def setParameterWHERE(index: Int, parameter: AnyRef, findAdv: Boolean): Unit = {
      captureParameter(index, parameter)
    }

    override def clearParameterWHERE(): Unit = {
      capturedParameters = Vector.empty
    }
  }

  private def capturingTab(columns: String*): (GridTab, CapturingGridTable) = {
    val tab = validationTab(columns: _*)
    val table = new CapturingGridTable
    val fieldsField = classOf[GridTable].getDeclaredField("m_fields")
    fieldsField.setAccessible(true)
    fieldsField.set(table, fieldsField.get(tab.getMTable))
    val tableField = classOf[GridTab].getDeclaredField("m_mTable")
    tableField.setAccessible(true)
    tableField.set(tab, table)
    val loadCompleteField = classOf[GridTab].getDeclaredField("m_loadComplete")
    loadCompleteField.setAccessible(true)
    loadCompleteField.setBoolean(tab, true)
    (tab, table)
  }

  /** Build SELECT and COUNT SQL without executing either statement. */
  private def generatedSql(whereClause: String): (String, String) = {
    val tab = validationTab("Name")
    val table = new GridTable(new Properties(), 0, "C_Order", 0, 0, false)
    val fieldsField = classOf[GridTable].getDeclaredField("m_fields")
    fieldsField.setAccessible(true)
    fieldsField.set(table, fieldsField.get(tab.getMTable))
    table.setSelectWhereClause(whereClause, false, 0)
    val create = classOf[GridTable].getDeclaredMethod("createSelectSql")
    create.setAccessible(true)
    create.invoke(table)
    val sqlField = classOf[GridTable].getDeclaredField("m_SQL")
    val countField = classOf[GridTable].getDeclaredField("m_SQL_Count")
    sqlField.setAccessible(true)
    countField.setAccessible(true)
    (sqlField.get(table).asInstanceOf[String], countField.get(table).asInstanceOf[String])
  }

  /** Record the actual GridTable loader bindings without opening a connection. */
  private def statementCalls(countSQL: Boolean): Vector[(String, Int, AnyRef)] = {
    val table = new GridTable(new Properties(), 0, "C_Order", 0, 0, false)
    table.setParameterSELECT(0, "select")
    table.setParameterWHERE(0, Int.box(7))
    table.setParameterWHERE(1, "where")
    val loaderClass = Class.forName("org.compiere.model.GridTable$Loader")
    val constructor = loaderClass.getDeclaredConstructor(classOf[GridTable])
    constructor.setAccessible(true)
    val loader = constructor.newInstance(table)
    val calls = scala.collection.mutable.ArrayBuffer[(String, Int, AnyRef)]()
    val handler = new InvocationHandler {
      override def invoke(proxy: AnyRef, method: java.lang.reflect.Method, args: Array[AnyRef]): AnyRef = {
        if (method.getName.startsWith("set") && args != null && args.length == 2)
          calls += ((method.getName, args(0).asInstanceOf[java.lang.Integer].intValue(), args(1)))
        if (method.getReturnType == java.lang.Void.TYPE) null
        else if (method.getReturnType == java.lang.Boolean.TYPE) java.lang.Boolean.FALSE
        else if (method.getReturnType == java.lang.Integer.TYPE) Int.box(0)
        else if (method.getReturnType == java.lang.Long.TYPE) java.lang.Long.valueOf(0L)
        else null
      }
    }
    val statement = Proxy.newProxyInstance(classOf[PreparedStatement].getClassLoader,
      Array(classOf[PreparedStatement]), handler).asInstanceOf[PreparedStatement]
    val method = loaderClass.getDeclaredMethod("setParameter", classOf[PreparedStatement], java.lang.Boolean.TYPE)
    method.setAccessible(true)
    method.invoke(loader, statement, Boolean.box(countSQL))
    calls.toVector
  }

  /** A statement proxy that runs the real GridTable loader without a database. */
  private def defaultValue(method: java.lang.reflect.Method): AnyRef = {
    val returnType = method.getReturnType
    if (returnType == java.lang.Void.TYPE) null
    else if (returnType == java.lang.Boolean.TYPE) java.lang.Boolean.FALSE
    else if (returnType == java.lang.Integer.TYPE) Int.box(0)
    else if (returnType == java.lang.Long.TYPE) java.lang.Long.valueOf(0L)
    else null
  }

  private class LoaderStubTable extends GridTable(new Properties(), 0, "C_Order", 0, 0, false) {
    val preparedSql = scala.collection.mutable.ArrayBuffer[String]()
    val calls = scala.collection.mutable.ArrayBuffer[(String, String, Int, AnyRef)]()
    var executeQueryCount = 0
    var failBindingSql = ""
    var failAllBindings = false

    private def resultSetProxy(): ResultSet = {
      val handler = new InvocationHandler {
        override def invoke(proxy: AnyRef, method: java.lang.reflect.Method, args: Array[AnyRef]): AnyRef = {
          if (method.getName == "next") java.lang.Boolean.FALSE
          else if (method.getName == "getInt") Int.box(0)
          else defaultValue(method)
        }
      }
      Proxy.newProxyInstance(classOf[ResultSet].getClassLoader,
        Array(classOf[ResultSet]), handler).asInstanceOf[ResultSet]
    }

    override def prepareGridStatement(sql: String, trxName: String): PreparedStatement = {
      preparedSql += sql
      val handler = new InvocationHandler {
        override def invoke(proxy: AnyRef, method: java.lang.reflect.Method, args: Array[AnyRef]): AnyRef = {
          val name = method.getName
          if (name == "executeQuery") {
            executeQueryCount += 1
            resultSetProxy()
          } else if (name.startsWith("set") && args != null && args.length == 2) {
            val index = args(0).asInstanceOf[java.lang.Integer].intValue()
            calls += ((sql, name, index, args(1)))
            if (failAllBindings || failBindingSql == sql)
              throw new SQLException("stub binding failure")
            null
          } else
            defaultValue(method)
        }
      }
      Proxy.newProxyInstance(classOf[PreparedStatement].getClassLoader,
        Array(classOf[PreparedStatement]), handler).asInstanceOf[PreparedStatement]
    }
  }

  private def loaderStubTable(): LoaderStubTable = {
    val table = new LoaderStubTable
    val tab = validationTab("Name")
    val fieldsField = classOf[GridTable].getDeclaredField("m_fields")
    fieldsField.setAccessible(true)
    fieldsField.set(table, fieldsField.get(tab.getMTable))
    table
  }

  private def setGridField(table: GridTable, name: String, value: AnyRef): Unit = {
    val field = classOf[GridTable].getDeclaredField(name)
    field.setAccessible(true)
    field.set(table, value)
  }

  private def loaderFor(table: GridTable, selectSQL: String, countSQL: String): AnyRef = {
    setGridField(table, "m_SQL", selectSQL)
    setGridField(table, "m_SQL_Count", countSQL)
    val loaderClass = Class.forName("org.compiere.model.GridTable$Loader")
    val constructor = loaderClass.getDeclaredConstructor(classOf[GridTable])
    constructor.setAccessible(true)
    constructor.newInstance(table)
  }

  private def openLoader(loader: AnyRef, maxRows: Int): Int = {
    val method = loader.getClass.getDeclaredMethod("open", classOf[Int])
    method.setAccessible(true)
    method.invoke(loader, Int.box(maxRows)).asInstanceOf[Int]
  }

  /** Model the servlet boundary: only a valid, active query may be executed. */
  private def requestQuery(requestParameters: Map[String, String]): Option[MQuery] = {
    val query = new MQuery("C_BPartner")
    try {
      MQuery.applyFindAdvRequest(query, parameterLookup(requestParameters), allowedColumns, false)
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

  Feature("FindAdv queries use the production bound channel") {

    Scenario("a structured Name clause reaches GridTable as bound SQL and its original value") {
      val payload = "' OR 1=1 --"
      val (tab, table) = capturingTab("Name")
      val query = new MQuery("C_Order")
      MQuery.applyFindAdvRequest(query, parameterLookup(Map(
        "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> payload)),
        java.util.Arrays.asList("Name"), false)
      tab.setQuery(query)
      tab.query(false)

      assert(table.capturedWhere.contains("(Name LIKE ?)"), table.capturedWhere)
      assert(!table.capturedWhere.contains(payload), table.capturedWhere)
      assert(table.capturedParameters == Vector(payload), table.capturedParameters.toString)
    }

    Scenario("a FindAdv ID clause binds an Integer in placeholder order") {
      val (tab, table) = capturingTab("C_DocTypeTarget_ID")
      val query = new MQuery("C_Order")
      MQuery.applyFindAdvRequest(query, parameterLookup(Map(
        "findField0" -> "C_DocTypeTarget_ID", "findOperator0" -> "BETWEEN",
        "findValue0" -> "1", "findToValue0" -> "2")),
        java.util.Arrays.asList("C_DocTypeTarget_ID"), false)
      tab.setQuery(query)
      tab.query(false)

      assert(table.capturedWhere.contains("(C_DocTypeTarget_ID BETWEEN ? AND ?)"), table.capturedWhere)
      assert(table.capturedParameters == Vector(Int.box(1), Int.box(2)), table.capturedParameters.toString)
    }

    Scenario("multiple FindAdv clauses retain placeholder order") {
      val payload = "Acme%"
      val (tab, table) = capturingTab("Name", "C_DocTypeTarget_ID")
      val query = new MQuery("C_Order")
      MQuery.applyFindAdvRequest(query, parameterLookup(Map(
        "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> payload,
        "findField1" -> "C_DocTypeTarget_ID", "findOperator1" -> "BETWEEN",
        "findValue1" -> "1", "findToValue1" -> "2")),
        java.util.Arrays.asList("Name", "C_DocTypeTarget_ID"), false)
      tab.setQuery(query)
      tab.query(false)

      assert(table.capturedWhere.contains("Name LIKE ? AND C_DocTypeTarget_ID BETWEEN ? AND ?"), table.capturedWhere)
      assert(table.capturedParameters == Vector(payload, Int.box(1), Int.box(2)), table.capturedParameters.toString)
    }

    Scenario("a value that cannot be converted retains literal fallback") {
      val (tab, table) = capturingTab("C_DocTypeTarget_ID")
      val query = new MQuery("C_Order")
      MQuery.applyFindAdvRequest(query, parameterLookup(Map(
        "findField0" -> "C_DocTypeTarget_ID", "findOperator0" -> "=", "findValue0" -> "not-an-integer")),
        java.util.Arrays.asList("C_DocTypeTarget_ID"), false)
      tab.setQuery(query)
      tab.query(false)

      assert(table.capturedParameters.isEmpty, table.capturedParameters.toString)
      assert(table.capturedWhere.contains(query.getWhereClause(false)), table.capturedWhere)
      assert(!table.capturedWhere.contains("?"), table.capturedWhere)
    }

    Scenario("a literal query after a bound query clears old parameters") {
      val (tab, table) = capturingTab("Name")
      val findAdv = new MQuery("C_Order")
      MQuery.applyFindAdvRequest(findAdv, parameterLookup(Map(
        "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> "Acme%")),
        java.util.Arrays.asList("Name"), false)
      tab.setQuery(findAdv)
      tab.query(false)
      assert(table.capturedParameters == Vector("Acme%"), table.capturedParameters.toString)

      val ordinary = new MQuery("C_Order")
      ordinary.addRestriction("Name", MQuery.LIKE, "Literal%")
      tab.setQuery(ordinary)
      tab.query(false)
      assert(table.capturedParameters.isEmpty, table.capturedParameters.toString)
      assert(table.capturedWhere.contains("Name LIKE 'Literal%'"), table.capturedWhere)
    }

    Scenario("the bound clause reaches both SELECT and COUNT SQL") {
      val (select, count) = generatedSql("(Name LIKE ?)")
      assert(select.contains("(Name LIKE ?)"), select)
      assert(count.contains("SELECT COUNT(*) FROM C_Order"), count)
      assert(count.contains("(Name LIKE ?)"), count)
    }

    Scenario("the GridTable binder orders SELECT and WHERE values and omits SELECT values for COUNT") {
      val select = statementCalls(false)
      assert(select == Vector(("setString", 1, "select"), ("setInt", 2, Int.box(7)),
        ("setString", 3, "where")), select.toString)
      val count = statementCalls(true)
      assert(count == Vector(("setInt", 1, Int.box(7)), ("setString", 2, "where")), count.toString)
    }

    Scenario("the real loader orders FindAdv SELECT and COUNT parameters and retains access SQL") {
      val table = loaderStubTable()
      val selectSQL = "SELECT ? FROM C_Order WHERE (Name LIKE ?) AND C_Order.AD_Client_ID=11"
      val countSQL = "SELECT COUNT(*) FROM C_Order WHERE (Name LIKE ?) AND C_Order.AD_Client_ID=11"
      val loader = loaderFor(table, selectSQL, countSQL)
      table.setParameterSELECT(0, "select", true)
      table.setParameterWHERE(0, "Acme%", true)
      table.setParameterWHERE(1, Int.box(7), true)

      val rows = openLoader(loader, 0)
      assert(rows == 0, rows.toString)
      assert(table.preparedSql.toVector == Vector(countSQL, selectSQL), table.preparedSql.toString)
      assert(table.executeQueryCount == 2, table.executeQueryCount.toString)
      val selectCalls = table.calls.filter(_._1 == selectSQL).toVector
      val countCalls = table.calls.filter(_._1 == countSQL).toVector
      assert(selectCalls == Vector(
        (selectSQL, "setString", 1, "select"),
        (selectSQL, "setString", 2, "Acme%"),
        (selectSQL, "setInt", 3, Int.box(7))), selectCalls.toString)
      assert(countCalls == Vector(
        (countSQL, "setString", 1, "Acme%"),
        (countSQL, "setInt", 2, Int.box(7))), countCalls.toString)
      assert(selectSQL.contains("C_Order.AD_Client_ID=11") && countSQL.contains("C_Order.AD_Client_ID=11"))
    }

    Scenario("non-FindAdv Boolean and Timestamp values retain legacy String binding") {
      val table = loaderStubTable()
      val selectSQL = "SELECT * FROM C_Order WHERE Active=? AND Created=? AND C_Order.AD_Client_ID=11"
      val countSQL = "SELECT COUNT(*) FROM C_Order WHERE Active=? AND Created=? AND C_Order.AD_Client_ID=11"
      val loader = loaderFor(table, selectSQL, countSQL)
      val timestamp = new Timestamp(0L)
      table.setParameterWHERE(0, java.lang.Boolean.TRUE)
      table.setParameterWHERE(1, timestamp)

      val rows = openLoader(loader, 0)
      assert(rows == 0, rows.toString)
      val selectCalls = table.calls.filter(_._1 == selectSQL).toVector
      val countCalls = table.calls.filter(_._1 == countSQL).toVector
      assert(selectCalls == Vector(
        (selectSQL, "setString", 1, "true"),
        (selectSQL, "setString", 2, timestamp.toString)), selectCalls.toString)
      assert(countCalls == Vector(
        (countSQL, "setString", 1, "true"),
        (countSQL, "setString", 2, timestamp.toString)), countCalls.toString)
      assert(!table.calls.exists(_._2 == "setTimestamp"), table.calls.toString)
    }

    Scenario("a FindAdv COUNT binding failure fails closed without executing") {
      val table = loaderStubTable()
      val selectSQL = "SELECT Name FROM C_Order WHERE (Name LIKE ?) AND C_Order.AD_Client_ID=11"
      val countSQL = "SELECT COUNT(*) FROM C_Order WHERE (Name LIKE ?) AND C_Order.AD_Client_ID=11"
      val loader = loaderFor(table, selectSQL, countSQL)
      table.setParameterWHERE(0, "Acme%", true)
      table.failBindingSql = countSQL

      val rows = openLoader(loader, 0)
      assert(rows == -1, rows.toString)
      assert(table.executeQueryCount == 0, table.executeQueryCount.toString)
      assert(table.calls.exists(_._1 == countSQL), table.calls.toString)
    }

    Scenario("a FindAdv SELECT binding failure does not execute the failed statement") {
      val table = loaderStubTable()
      val selectSQL = "SELECT Name FROM C_Order WHERE (Name LIKE ?) AND C_Order.AD_Client_ID=11"
      val countSQL = "SELECT COUNT(*) FROM C_Order WHERE (Name LIKE ?) AND C_Order.AD_Client_ID=11"
      val loader = loaderFor(table, selectSQL, countSQL)
      table.setParameterWHERE(0, "Acme%", true)
      table.failBindingSql = selectSQL

      val rows = openLoader(loader, 0)
      assert(rows == -1, rows.toString)
      assert(table.executeQueryCount == 1, table.executeQueryCount.toString)
      assert(table.calls.exists(_._1 == selectSQL), table.calls.toString)
    }

    Scenario("GridTable.open propagates a FindAdv binding failure") {
      val table = loaderStubTable()
      table.setSelectWhereClause("(Name LIKE ?)", false, 0)
      table.setParameterWHERE(0, "Acme%", true)
      table.failAllBindings = true

      assert(!table.open(0), "the public open method must fail closed")
      assert(table.executeQueryCount == 0, table.executeQueryCount.toString)
    }

    Scenario("an ordinary restriction retains the literal production path") {
      val payload = "' OR 1=1 --"
      val (tab, table) = capturingTab("Name")
      val query = new MQuery("C_Order")
      query.addRestriction("Name", MQuery.LIKE, payload)
      tab.setQuery(query)
      tab.query(false)

      assert(table.capturedParameters.isEmpty, table.capturedParameters.toString)
      assert(table.capturedWhere.contains(query.getWhereClause(false)), table.capturedWhere)
      assert(table.capturedWhere.contains("Name LIKE ''' OR 1=1 --'"), table.capturedWhere)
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
    def findRepositoryRoot(currentDirectory: java.nio.file.Path): Option[java.nio.file.Path] =
      if (currentDirectory == null) None
      else if (Files.exists(currentDirectory.resolve(anchor))) Some(currentDirectory)
      else findRepositoryRoot(currentDirectory.getParent)

    findRepositoryRoot(Paths.get("").toAbsolutePath())
      .getOrElse(fail(s"repository root containing $anchor was not found"))
  }

  private def read(source: String): String =
    Files.readString(repoRoot.resolve(source), StandardCharsets.UTF_8)

  private def javaMethodBody(source: String, signature: String): String = {
    val start = source.indexOf(signature)
    assert(start >= 0, s"$signature was not found")
    val end = source.indexOf("\n\t}", start)
    assert(end > start, s"the end of $signature was not found")
    source.substring(start, end)
  }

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

  Feature("Mobile FindAdv submits through the GET validation path") {

    val mobileSource = "org.compiere.mobile/WEB-INF/src/org/compiere/mobile/WFindAdv.java"

    Scenario("the advanced FindAdv form uses GET") {
      val text = read(mobileSource)
      assert(text.contains("new form(MobileEnv.getBaseDirectory(\"/WWindow\"), form.METHOD_GET, form.ENC_DEFAULT)"),
        "mobile advanced FindAdv must submit structured clauses with GET")
    }

    Scenario("the simple FIND form retains GET") {
      val text = read(mobileSource)
      assert(text.contains("form myForm = new form(\"WWindow\", form.METHOD_GET);"),
        "simple FIND must retain its existing GET form")
    }
  }

  Feature("Cloned FindAdv clause removal keeps request indices contiguous") {

    val findAdvs = List(
      "org.compiere.mobile/WEB-INF/src/org/compiere/mobile/WFindAdv.java",
      "serverApps/src/main/servlet/org/compiere/www/WFindAdv.java")

    findAdvs.foreach { source =>
      Scenario(s"$source removes cloned rows and renumbers all clause controls") {
        val text = read(source)
        assert(text.contains("function removeFindAdvClause(row)"), s"$source has no removal handler")
        assert(text.contains("row.id === 'clauseRow0'"), s"$source does not protect row 0")
        assert(text.contains("row.parentNode.removeChild(row)"), s"$source does not remove the selected row")
        assert(text.contains("function renumberFindAdvClauses()"), s"$source has no renumbering handler")
        assert(text.contains("renumberFindAdvClauses();"), s"$source does not renumber after removal")
        assert(text.contains("var rows = document.getElementsByTagName('tr');"), s"$source does not inspect clause rows")
        assert(text.contains("row.id = 'clauseRow' + n;"), s"$source does not renumber row IDs")
        assert(text.contains("elements[j].name = elements[j].name.replace("), s"$source does not renumber field names")
        assert(text.contains("elements[j].id = elements[j].id.replace("), s"$source does not renumber control IDs")
        assert(text.contains("remove.value = 'Remove'"), s"$source has no removal control")
        assert(text.contains("remove.onclick = function() { removeFindAdvClause(this.parentNode.parentNode); }"), s"$source does not connect the removal control to its row")
      }
    }

    Scenario("a renumbered request preserves every clause after a removed middle row") {
      val original = Map(
        "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> "Acme%",
        "findField1" -> "Value", "findOperator1" -> "=", "findValue1" -> "100", "findLogic1" -> "AND",
        "findField2" -> "DocumentNo", "findOperator2" -> "BETWEEN", "findValue2" -> "200",
        "findToValue2" -> "300", "findLogic2" -> "AND",
        "findField3" -> "Description", "findOperator3" -> "LIKE", "findValue3" -> "Widget", "findLogic3" -> "OR")
      val remaining = removeAndRenumber(original, 1)
      val expectedNames = Set(
        "findField0", "findOperator0", "findValue0",
        "findField1", "findOperator1", "findValue1", "findToValue1", "findLogic1",
        "findField2", "findOperator2", "findValue2", "findLogic2")
      assert(remaining.keySet == expectedNames, remaining.toString)
      assert((0 until 3).forall(index => remaining.contains("findField" + index)), remaining.toString)

      val query = applyRequest(remaining)
      assert(query.getRestrictionCount == 3)
      assert((0 until 3).map(index => query.getColumnName(index)).toVector ==
        Vector("Name", "DocumentNo", "Description"))
      assert(boundParameters(query) == Vector("Acme%", "200", "300", "Widget"))
      assert(!query.getBoundWhereClause(false).getSql.contains(" OR "), query.getBoundWhereClause(false).getSql)
    }
  }

  Feature("Simple FIND and structured FindAdv use separate virtual-column allowlists") {

    Scenario("a displayed virtual column keeps its base name only for simple FIND") {
      val tab = virtualColumnTab()
      val displayed = tab.getField(0)
      val hidden = tab.getField(1)
      assert(displayed.isDisplayed() && !hidden.isDisplayed())
      assert(displayed.getColumnName == "Name")
      assert(displayed.getColumnSQL(false) == "UPPER(Name)")
      assert(displayed.getColumnName != displayed.getColumnSQL(false))

      def rejected(params: Map[String, String], columns: java.util.Collection[String]): Unit = {
        val query = new MQuery("C_BPartner")
        intercept[IllegalArgumentException] {
          MQuery.applyFindAdvRequest(query, parameterLookup(params), columns, false)
        }
        assert(query.getRestrictionCount == 0)
        assert(boundParameters(query).isEmpty)
      }

      val simpleParams = Map("txtSQL" -> "FIND", "txtName" -> "Acme")
      val simple = new MQuery("C_BPartner")
      MQuery.applyFindAdvRequest(simple, parameterLookup(simpleParams),
        java.util.Arrays.asList(displayed.getColumnName()), false)
      assert(simple.getRestrictionCount == 1)
      assert(simple.getColumnName(0) == "Name")
      assert(simple.getOperator(0) == MQuery.LIKE)
      assert(simple.getBoundWhereClause(false).getSql == "(Name LIKE ?)")
      assert(boundParameters(simple) == Vector("Acme"))

      val mobile = new MQuery("C_BPartner")
      MQuery.applyFindAdvRequest(mobile, parameterLookup(simpleParams),
        java.util.Arrays.asList(displayed.getColumnName()), true)
      assert(mobile.getColumnName(0) == "UPPER(Name)")
      assert(boundParameters(mobile) == Vector("%ACME%"))

      val structuredParams = Map(
        "findField0" -> displayed.getColumnSQL(false),
        "findOperator0" -> "LIKE", "findValue0" -> "acme")
      val structured = new MQuery("C_BPartner")
      MQuery.applyFindAdvRequest(structured, parameterLookup(structuredParams),
        java.util.Arrays.asList(displayed.getColumnSQL(false)), false)
      assert(structured.getRestrictionCount == 1)
      assert(structured.getColumnName(0) == "UPPER(Name)")
      assert(structured.getOperator(0) == MQuery.LIKE)
      assert(structured.getBoundWhereClause(false).getSql.contains("UPPER(Name) LIKE ?"))
      assert(boundParameters(structured) == Vector("acme"))

      rejected(Map(
        "findField0" -> "Name", "findOperator0" -> "LIKE", "findValue0" -> "acme"),
        java.util.Arrays.asList(displayed.getColumnSQL(false)))
      rejected(Map("txtSQL" -> "FIND", "txtValue" -> "100"),
        java.util.Arrays.asList(displayed.getColumnName()))
      rejected(Map(
        "findField0" -> hidden.getColumnSQL(false),
        "findOperator0" -> "LIKE", "findValue0" -> "100"),
        java.util.Arrays.asList(displayed.getColumnSQL(false)))

      List(
        "org.compiere.mobile/WEB-INF/src/org/compiere/mobile/WWindow.java",
        "serverApps/src/main/servlet/org/compiere/www/WWindow.java").foreach { source =>
        val text = read(source)
        val simpleBody = javaMethodBody(text,
          "private static java.util.Set<String> findAllowedColumns(GridTab tab)")
        assert(simpleBody.contains("if (field.isDisplayed())"))
        assert(simpleBody.contains("allowed.add(field.getColumnName());"))
        val structuredBody = javaMethodBody(text,
          "private static java.util.Set<String> findAdvAllowedColumns(GridTab tab)")
        assert(structuredBody.contains("if (field.isDisplayed())"))
        assert(structuredBody.contains("allowed.add(field.getColumnSQL(false));"))
        assert(text.contains("? findAllowedColumns(ws.curTab)"))
        assert(text.contains(": findAdvAllowedColumns(ws.curTab)"))
      }
    }
  }
}
