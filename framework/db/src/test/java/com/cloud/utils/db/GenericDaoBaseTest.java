// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// with the License.  You may obtain a copy of the License at
//
//   http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.
package com.cloud.utils.db;

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import org.apache.commons.lang3.StringUtils;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import javax.persistence.EntityExistsException;

@RunWith(MockitoJUnitRunner.class)
public class GenericDaoBaseTest {
    @Mock
    ResultSet resultSet;
    @Mock
    SQLException mockedSQLException;

    private static final DbTestDao dbTestDao = new DbTestDao();
    private static final String INTEGRITY_CONSTRAINT_VIOLATION = "23000";
    private static final int DUPLICATE_ENTRY_ERRO_CODE = 1062;

    GenericDaoBase genericDaoBaseMock = Mockito.mock(GenericDaoBase.class, Mockito.CALLS_REAL_METHODS);

    @Before
    public void prepareTests() throws SQLException {
        Mockito.when(resultSet.getObject(1)).thenReturn(false);
        Mockito.when(resultSet.getBoolean(1)).thenReturn(false);
        Mockito.when(resultSet.getObject(1)).thenReturn((short) 1);
        Mockito.when(resultSet.getShort(1)).thenReturn((short) 1);
        Mockito.when(resultSet.getObject(1)).thenReturn(0.1f);
        Mockito.when(resultSet.getFloat(1)).thenReturn(0.1f);
        Mockito.when(resultSet.getObject(1)).thenReturn(0.1d);
        Mockito.when(resultSet.getDouble(1)).thenReturn(0.1d);
        Mockito.when(resultSet.getObject(1)).thenReturn(1l);
        Mockito.when(resultSet.getLong(1)).thenReturn(1l);
        Mockito.when(resultSet.getInt(1)).thenReturn(1);
        Mockito.when(resultSet.getObject(1)).thenReturn((byte) 1);
        Mockito.when(resultSet.getByte(1)).thenReturn((byte) 1);
    }

    @Test
    public void getObjectBoolean() throws SQLException {
        Assert.assertFalse(GenericDaoBase
                .getObject(Boolean.class, resultSet, 1));
        Mockito.verify(resultSet).getBoolean(1);
    }

    @Test
    public void getObjectPrimitiveBoolean() throws SQLException {
        Assert.assertFalse(GenericDaoBase
                .getObject(boolean.class, resultSet, 1));
        Mockito.verify(resultSet).getBoolean(1);
    }

    @Test
    public void getObjectPrimitiveShort() throws SQLException {
        Assert.assertEquals(Short.valueOf((short) 1),
                GenericDaoBase.getObject(short.class, resultSet, 1));
        Mockito.verify(resultSet).getShort(1);
    }

    @Test
    public void getObjectShort() throws SQLException {
        Assert.assertEquals(Short.valueOf((short) 1),
                GenericDaoBase.getObject(Short.class, resultSet, 1));
        Mockito.verify(resultSet).getShort(1);
    }

    @Test
    public void getObjectFloat() throws SQLException {
        Assert.assertEquals(0.1f,
                GenericDaoBase.getObject(Float.class, resultSet, 1), 0.1);
        Mockito.verify(resultSet).getFloat(1);
    }

    @Test
    public void getObjectPrimitiveFloat() throws SQLException {
        Assert.assertEquals(0.1f,
                GenericDaoBase.getObject(float.class, resultSet, 1), 0.1);
        Mockito.verify(resultSet).getFloat(1);
    }

    @Test
    public void getObjectPrimitiveDouble() throws SQLException {
        Assert.assertEquals(0.1d,
                GenericDaoBase.getObject(double.class, resultSet, 1), 0.1);
        Mockito.verify(resultSet).getDouble(1);
    }

    @Test
    public void getObjectDouble() throws SQLException {
        Assert.assertEquals(0.1d,
                GenericDaoBase.getObject(Double.class, resultSet, 1), 0.1);
        Mockito.verify(resultSet).getDouble(1);
    }

    @Test
    public void getObjectLong() throws SQLException {
        Assert.assertEquals((Long) 1l,
                GenericDaoBase.getObject(Long.class, resultSet, 1));
        Mockito.verify(resultSet).getLong(1);
    }

    @Test
    public void getObjectPrimitiveLong() throws SQLException {
        Assert.assertEquals((Long) 1l,
                GenericDaoBase.getObject(long.class, resultSet, 1));
        Mockito.verify(resultSet).getLong(1);
    }

    @Test
    public void getObjectPrimitiveInt() throws SQLException {
        Assert.assertEquals((Integer) 1,
                GenericDaoBase.getObject(int.class, resultSet, 1));
        Mockito.verify(resultSet).getInt(1);
    }

    @Test
    public void getObjectInteger() throws SQLException {
        Assert.assertEquals((Integer) 1,
                GenericDaoBase.getObject(Integer.class, resultSet, 1));
        Mockito.verify(resultSet).getInt(1);
    }

    @Test
    public void getObjectPrimitiveByte() throws SQLException {
        Assert.assertTrue((byte) 1 == GenericDaoBase.getObject(byte.class,
                resultSet, 1));
        Mockito.verify(resultSet).getByte(1);
    }

    @Test
    public void handleEntityExistsExceptionTestNoMatchForEntityExists() {
        Mockito.when(mockedSQLException.getErrorCode()).thenReturn(123);
        Mockito.when(mockedSQLException.getSQLState()).thenReturn("123");
        GenericDaoBase.handleEntityExistsException(mockedSQLException);
    }

    @Test
    public void handleEntityExistsExceptionTestIntegrityConstraint() {
        Mockito.when(mockedSQLException.getErrorCode()).thenReturn(123);
        Mockito.when(mockedSQLException.getSQLState()).thenReturn(INTEGRITY_CONSTRAINT_VIOLATION);
        GenericDaoBase.handleEntityExistsException(mockedSQLException);
    }

    @Test
    public void handleEntityExistsExceptionTestIntegrityConstraintNull() {
        Mockito.when(mockedSQLException.getErrorCode()).thenReturn(123);
        Mockito.when(mockedSQLException.getSQLState()).thenReturn(null);
        GenericDaoBase.handleEntityExistsException(mockedSQLException);
    }

    @Test
    public void handleEntityExistsExceptionTestDuplicateEntryErrorCode() {
        Mockito.when(mockedSQLException.getErrorCode()).thenReturn(DUPLICATE_ENTRY_ERRO_CODE);
        Mockito.when(mockedSQLException.getSQLState()).thenReturn("123");
        GenericDaoBase.handleEntityExistsException(mockedSQLException);
    }

    @Test(expected = EntityExistsException.class)
    public void handleEntityExistsExceptionTestExpectEntityExistsException() {
        Mockito.when(mockedSQLException.getErrorCode()).thenReturn(DUPLICATE_ENTRY_ERRO_CODE);
        Mockito.when(mockedSQLException.getSQLState()).thenReturn(INTEGRITY_CONSTRAINT_VIOLATION);
        GenericDaoBase.handleEntityExistsException(mockedSQLException);
    }

    @Test
    public void checkCountOfRecordsAgainstTheResultSetSizeTestCountHigherThanResultSetSize() {
        int count = 10;
        int resultSetSize = 5;

        int result = genericDaoBaseMock.checkCountOfRecordsAgainstTheResultSetSize(count, resultSetSize);

        Assert.assertEquals(count, result);
    }

    @Test
    public void checkCountOfRecordsAgainstTheResultSetSizeTestCountEqualToResultSetSize() {
        int count = 10;
        int resultSetSize = 10;

        int result = genericDaoBaseMock.checkCountOfRecordsAgainstTheResultSetSize(count, resultSetSize);

        Assert.assertEquals(count, result);
        Assert.assertEquals(resultSetSize, result);
    }

    @Test
    public void checkCountOfRecordsAgainstTheResultSetSizeTestCountSmallerThanResultSetSize() {
        int count = 5;
        int resultSetSize = 10;

        int result = genericDaoBaseMock.checkCountOfRecordsAgainstTheResultSetSize(count, resultSetSize);

        Assert.assertEquals(resultSetSize, result);
    }

    @Test
    public void addJoinsTest() {
        StringBuilder joinString = new StringBuilder();
        Collection<JoinBuilder<SearchCriteria<?>>> joins = new ArrayList<>();

        Attribute attr1 = new Attribute("table1", "column1");
        Attribute attr2 = new Attribute("table2", "column2");
        Attribute attr3 = new Attribute("table3", "column1");
        Attribute attr4 = new Attribute("table4", "column2");
        Attribute attr5 = new Attribute("table3", "column1");
        Attribute attr6 = new Attribute("XYZ");

        joins.add(new JoinBuilder<>("", dbTestDao.createSearchCriteria(), attr1, attr2, JoinBuilder.JoinType.INNER));
        joins.add(new JoinBuilder<>("", dbTestDao.createSearchCriteria(),
                new Attribute[]{attr3, attr5}, new Attribute[]{attr4, attr6}, JoinBuilder.JoinType.INNER, JoinBuilder.JoinCondition.OR));
        dbTestDao.addJoins(joinString, joins);

        Assert.assertEquals(" INNER JOIN table2 ON table1.column1=table2.column2 " +
                " INNER JOIN table4 ON table3.column1=table4.column2 OR table3.column1=? ", joinString.toString());
    }

    @Test
    public void multiJoinSameTableTest() {
        StringBuilder joinString = new StringBuilder();
        Collection<JoinBuilder<SearchCriteria<?>>> joins = new ArrayList<>();

        Attribute tAc1 = new Attribute("tableA", "column1");
        Attribute tAc2 = new Attribute("tableA", "column2");
        Attribute tAc3 = new Attribute("tableA", "column3");
        Attribute tBc2 = new Attribute("tableB", "column2");
        Attribute tCc3 = new Attribute("tableC", "column3");
        Attribute tDc4 = new Attribute("tableD", "column4");
        Attribute tDc5 = new Attribute("tableD", "column5");
        Attribute attr = new Attribute(123);

        joins.add(new JoinBuilder<>("tableA1Alias", dbTestDao.createSearchCriteria(), tBc2, tAc1, JoinBuilder.JoinType.INNER));
        joins.add(new JoinBuilder<>("tableA2Alias", dbTestDao.createSearchCriteria(), tCc3, tAc2, JoinBuilder.JoinType.INNER));
        joins.add(new JoinBuilder<>("tableA3Alias", dbTestDao.createSearchCriteria(),
                new Attribute[]{tDc4, tDc5}, new Attribute[]{tAc3, attr}, JoinBuilder.JoinType.INNER, JoinBuilder.JoinCondition.AND));
        dbTestDao.addJoins(joinString, joins);

        Assert.assertEquals(" INNER JOIN tableA tableA1Alias ON tableB.column2=tableA1Alias.column1 " +
                " INNER JOIN tableA tableA2Alias ON tableC.column3=tableA2Alias.column2 " +
                " INNER JOIN tableA tableA3Alias ON tableD.column4=tableA3Alias.column3 AND tableD.column5=? ", joinString.toString());
    }


    @Test
    public void testLockOneRandomRowUsesRandomFilter() {
        // Create a mock DAO to test lockOneRandomRow behavior
        GenericDaoBase<DbTestVO, Long> testDao = Mockito.mock(GenericDaoBase.class);

        // Capture the filter passed to the search method
        final Filter[] capturedFilter = new Filter[1];

        Mockito.when(testDao.lockOneRandomRow(Mockito.any(SearchCriteria.class), Mockito.anyBoolean()))
                .thenCallRealMethod();

        Mockito.when(testDao.search(Mockito.any(SearchCriteria.class), Mockito.any(Filter.class),
                        Mockito.anyBoolean(), Mockito.anyBoolean()))
                .thenAnswer(invocation -> {
                    capturedFilter[0] = invocation.getArgument(1);
                    return new ArrayList<DbTestVO>();
                });

        SearchCriteria<DbTestVO> sc = Mockito.mock(SearchCriteria.class);
        testDao.lockOneRandomRow(sc, true);

        // Verify that the filter uses random ordering
        Assert.assertNotNull(capturedFilter[0]);
        Assert.assertNotNull(capturedFilter[0].getOrderBy());
        Assert.assertTrue(capturedFilter[0].getOrderBy().contains("ORDER BY RAND()"));
        Assert.assertTrue(capturedFilter[0].getOrderBy().contains("LIMIT 1"));
    }

    @Test
    public void testLockOneRandomRowReturnsNullOnEmptyResult() {
        GenericDaoBase<DbTestVO, Long> testDao = Mockito.mock(GenericDaoBase.class);

        Mockito.when(testDao.lockOneRandomRow(Mockito.any(SearchCriteria.class), Mockito.anyBoolean()))
                .thenCallRealMethod();

        Mockito.when(testDao.search(Mockito.any(SearchCriteria.class), Mockito.any(Filter.class),
                        Mockito.anyBoolean(), Mockito.anyBoolean()))
                .thenReturn(new ArrayList<DbTestVO>());

        SearchCriteria<DbTestVO> sc = Mockito.mock(SearchCriteria.class);
        DbTestVO result = testDao.lockOneRandomRow(sc, true);

        Assert.assertNull(result);
    }

    @Test
    public void testLockOneRandomRowReturnsFirstElement() {
        GenericDaoBase<DbTestVO, Long> testDao = Mockito.mock(GenericDaoBase.class);
        DbTestVO expectedResult = new DbTestVO();
        List<DbTestVO> resultList = new ArrayList<>();
        resultList.add(expectedResult);

        Mockito.when(testDao.lockOneRandomRow(Mockito.any(SearchCriteria.class), Mockito.anyBoolean()))
                .thenCallRealMethod();

        Mockito.when(testDao.search(Mockito.any(SearchCriteria.class), Mockito.any(Filter.class),
                        Mockito.anyBoolean(), Mockito.anyBoolean()))
                .thenReturn(resultList);

        SearchCriteria<DbTestVO> sc = Mockito.mock(SearchCriteria.class);
        DbTestVO result = testDao.lockOneRandomRow(sc, true);

        Assert.assertNotNull(result);
        Assert.assertEquals(expectedResult, result);
    }

    @Test
    public void gmtCalendarUsesGmtTimeZone() {
        Calendar calendar = GenericDaoBase.gmtCalendar();

        Assert.assertEquals(TimeZone.getTimeZone("GMT"), calendar.getTimeZone());
    }

    @Test
    public void gmtCalendarReturnsFreshInstancePerCall() {
        Assert.assertNotSame(GenericDaoBase.gmtCalendar(), GenericDaoBase.gmtCalendar());
    }

    @Test
    public void temporalSqlTypeDate() {
        Attribute attr = new Attribute("table", "column");
        attr.flags = Attribute.Flag.Date.setTrue(attr.flags);

        Assert.assertEquals(Types.DATE, GenericDaoBase.temporalSqlType(attr));
    }

    @Test
    public void temporalSqlTypeTime() {
        Attribute attr = new Attribute("table", "column");
        attr.flags = Attribute.Flag.Time.setTrue(attr.flags);

        Assert.assertEquals(Types.TIME, GenericDaoBase.temporalSqlType(attr));
    }

    @Test
    public void temporalSqlTypeDefaultsToTimestamp() {
        Attribute attr = new Attribute("table", "column");
        attr.flags = Attribute.Flag.TimeStamp.setTrue(attr.flags);

        Assert.assertEquals(Types.TIMESTAMP, GenericDaoBase.temporalSqlType(attr));
    }

    @Test
    public void getObjectDateReadsViaGmtTimestamp() throws SQLException {
        Timestamp ts = new Timestamp(1_700_000_000_000L);
        Mockito.when(resultSet.getTimestamp(Mockito.eq(2), Mockito.any(Calendar.class))).thenReturn(ts);

        Date result = GenericDaoBase.getObject(Date.class, resultSet, 2);

        Assert.assertEquals(ts.getTime(), result.getTime());
    }

    @Test
    public void getObjectDateNullTimestampReturnsNull() throws SQLException {
        Mockito.when(resultSet.getTimestamp(Mockito.eq(3), Mockito.any(Calendar.class))).thenReturn(null);

        Assert.assertNull(GenericDaoBase.getObject(Date.class, resultSet, 3));
    }

    @Test
    public void getObjectCalendarReadsViaGmtTimestamp() throws SQLException {
        Timestamp ts = new Timestamp(1_700_000_000_000L);
        Mockito.when(resultSet.getTimestamp(Mockito.eq(4), Mockito.any(Calendar.class))).thenReturn(ts);

        Calendar result = GenericDaoBase.getObject(Calendar.class, resultSet, 4);

        Assert.assertEquals(ts.getTime(), result.getTimeInMillis());
    }

    @Test
    public void getObjectCalendarNullTimestampReturnsNull() throws SQLException {
        Mockito.when(resultSet.getTimestamp(Mockito.eq(5), Mockito.any(Calendar.class))).thenReturn(null);

        Assert.assertNull(GenericDaoBase.getObject(Calendar.class, resultSet, 5));
    }

    @Test
    public void addFilterWithLimitOnlyAppendsLimit() {
        StringBuilder sql = new StringBuilder("SELECT * FROM test");
        Filter filter = new Filter(10);
        dbTestDao.addFilter(sql, filter);
        Assert.assertEquals("SELECT * FROM test LIMIT 10", sql.toString());
    }

    @Test
    public void addFilterWithLimitOnlyDoesNotContainRand() {
        StringBuilder sql = new StringBuilder("SELECT * FROM test");
        Filter filter = new Filter(1);
        dbTestDao.addFilter(sql, filter);
        Assert.assertFalse(sql.toString().contains("RAND()"));
        Assert.assertTrue(sql.toString().endsWith("LIMIT 1"));
    }

    @Test
    public void addFilterWithRandomFilterContainsRand() {
        StringBuilder sql = new StringBuilder("SELECT * FROM test");
        Filter filter = new Filter(1, true);
        dbTestDao.addFilter(sql, filter);
        Assert.assertTrue(sql.toString().contains("ORDER BY RAND()"));
        Assert.assertTrue(sql.toString().contains("LIMIT 1"));
    }

    @Test
    public void addFilterWithOffsetAndLimit() {
        StringBuilder sql = new StringBuilder("SELECT * FROM test");
        Filter filter = new Filter(DbTestVO.class, "fieldString", true, 5L, 10L);
        dbTestDao.addFilter(sql, filter);
        String result = sql.toString();
        Assert.assertTrue(result.contains("ORDER BY"));
        Assert.assertTrue(result.contains("LIMIT 5, 10"));
    }

    @Test
    public void addFilterWithNullFilterIsNoOp() {
        StringBuilder sql = new StringBuilder("SELECT * FROM test");
        dbTestDao.addFilter(sql, null);
        Assert.assertEquals("SELECT * FROM test", sql.toString());
    }

    @Test
    public void addFilterWithOrderByAndLimitOnly() {
        StringBuilder sql = new StringBuilder("SELECT * FROM test");
        Filter filter = new Filter(25);
        filter.addOrderBy(DbTestVO.class, "fieldString", true);
        dbTestDao.addFilter(sql, filter);
        String result = sql.toString();
        Assert.assertTrue(result.contains("ORDER BY"));
        Assert.assertFalse(result.contains("RAND()"));
        Assert.assertTrue(result.contains("LIMIT 25"));
    }

    private Attribute stringAttributeOfTestVO() {
        for (Attribute attr : dbTestDao.getAllAttributes().values()) {
            if ("fld_string".equals(attr.columnName)) {
                return attr;
            }
        }
        throw new AssertionError("no fld_string attribute");
    }

    @Test
    public void prepareAttributeCutsWrittenValueTooLongByDefault() throws SQLException {
        PreparedStatement pstmt = Mockito.mock(PreparedStatement.class);

        dbTestDao.prepareAttribute(1, pstmt, stringAttributeOfTestVO(), StringUtils.repeat('a', 300), true);

        Mockito.verify(pstmt).setBytes(1, StringUtils.repeat('a', 255).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void prepareAttributeRefusesWrittenValueTooLongWhenConfigured() throws SQLException {
        PreparedStatement pstmt = Mockito.mock(PreparedStatement.class);
        GenericDaoBase.setRefusingValuesTooLong(() -> true);
        try {
            dbTestDao.prepareAttribute(1, pstmt, stringAttributeOfTestVO(), StringUtils.repeat('a', 300), true);
            Assert.fail("a value too long for its field must be refused");
        } catch (ValueTooLongException e) {
            Assert.assertTrue(e.getMessage().contains("fieldString"));
            Mockito.verifyNoInteractions(pstmt);
        } finally {
            GenericDaoBase.setRefusingValuesTooLong(null);
        }
    }

    @Test
    public void prepareAttributeCutsSearchValueTooLongEvenWhenRefusing() throws SQLException {
        PreparedStatement pstmt = Mockito.mock(PreparedStatement.class);
        GenericDaoBase.setRefusingValuesTooLong(() -> true);
        try {
            dbTestDao.prepareAttribute(1, pstmt, stringAttributeOfTestVO(), StringUtils.repeat('a', 300));
        } finally {
            GenericDaoBase.setRefusingValuesTooLong(null);
        }

        Mockito.verify(pstmt).setBytes(1, StringUtils.repeat('a', 255).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void prepareAttributeWritesValueThatFits() throws SQLException {
        PreparedStatement pstmt = Mockito.mock(PreparedStatement.class);
        GenericDaoBase.setRefusingValuesTooLong(() -> true);
        try {
            dbTestDao.prepareAttribute(1, pstmt, stringAttributeOfTestVO(), StringUtils.repeat('a', 255), true);
        } finally {
            GenericDaoBase.setRefusingValuesTooLong(null);
        }

        Mockito.verify(pstmt).setBytes(1, StringUtils.repeat('a', 255).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void isRefusingValuesTooLongIsFalseWhenSettingCannotBeRead() {
        GenericDaoBase.setRefusingValuesTooLong(() -> {
            throw new IllegalStateException("configuration not available yet");
        });
        try {
            Assert.assertFalse(GenericDaoBase.isRefusingValuesTooLong());
        } finally {
            GenericDaoBase.setRefusingValuesTooLong(null);
        }
    }

    @Test
    public void findFieldsShorterThanColumnsReportsFieldShorterThanColumn() {
        Map<String, Long> columnSizes = new HashMap<>();
        columnSizes.put("test.fld_string", 1024L);

        List<String> result = dbTestDao.findFieldsShorterThanColumns(columnSizes);

        Assert.assertEquals(1, result.size());
        Assert.assertTrue(result.get(0).contains("DbTestVO.fieldString"));
        Assert.assertTrue(result.get(0).contains("field length 255, column size 1024"));
    }

    @Test
    public void findFieldsShorterThanColumnsIgnoresFieldThatMatchesColumn() {
        Map<String, Long> columnSizes = new HashMap<>();
        columnSizes.put("test.fld_string", 255L);

        Assert.assertTrue(dbTestDao.findFieldsShorterThanColumns(columnSizes).isEmpty());
    }

    @Test
    public void findFieldsShorterThanColumnsIgnoresUnknownColumn() {
        Assert.assertTrue(dbTestDao.findFieldsShorterThanColumns(new HashMap<>()).isEmpty());
    }
}
