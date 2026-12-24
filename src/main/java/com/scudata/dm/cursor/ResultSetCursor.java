package com.scudata.dm.cursor;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;

import com.scudata.common.DBTypes;
import com.scudata.common.MessageManager;
import com.scudata.common.RQException;
import com.scudata.dm.BaseRecord;
import com.scudata.dm.Context;
import com.scudata.dm.DataStruct;
import com.scudata.dm.Sequence;
import com.scudata.dm.Table;
import com.scudata.resources.DataSetMessage;
import com.scudata.util.DatabaseUtil;

/**
 * 直接用已有的 ResultSet 取数的游标，不执行 SQL。
 * 继承 ICursor，具备 DBCursor 的全部外部接口，选项含义与 DBCursor 保持一致：
 * l 字段名转小写（有 Connection 时默认按 DatabaseMetaData.storesLowerCaseIdentifiers() 自动判定，
 *   显式给 l 可强制转小写以覆盖 Oracle 等标识符默认大写的库；L 可关闭自动小写）；
 * d BigDecimal 转 double；i 单列返回该列值组成的序列；
 * t/u 读取主键（u 需配合 t，主键取自 Connection 的元数据）；
 * x 关闭游标时同时关闭 Connection（ResultSet 与 Statement 总是随游标关闭）。
 * Statement/Connection 优先使用构造传入的对象，未传入时从 ResultSet 关联对象获取。
 *
 * @author bd
 */
public class ResultSetCursor extends ICursor {
	private ResultSet rs;
	private ResultSetMetaData rsmd;
	private Statement stmt;
	private Connection con;

	private String opt;
	private int dbType = DBTypes.UNKNOWN;
	private String dbCharset = null;
	private String toCharset = null;
	private boolean tranContent = false;
	private boolean bb = true;
	private boolean isAccessBug = true;
	private boolean isSingleField = false;

	/**
	 * 直接用 ResultSet 构建游标，Statement/Connection 从 ResultSet 关联对象获取
	 * @param rs ResultSet 结果集
	 */
	public ResultSetCursor(ResultSet rs) {
		this(rs, null, null, null, DBTypes.UNKNOWN, null, null, null);
	}

	/**
	 * 用 ResultSet 构建游标并登记到计算上下文
	 * @param rs ResultSet 结果集
	 * @param ctx 计算上下文
	 */
	public ResultSetCursor(ResultSet rs, Context ctx) {
		this(rs, null, null, null, DBTypes.UNKNOWN, null, null, ctx);
	}

	/**
	 * 用 ResultSet 构建游标，Statement/Connection 从 ResultSet 关联对象获取
	 * @param rs ResultSet 结果集
	 * @param opt 选项（l/L/d/i/t/u/x）
	 * @param ctx 计算上下文
	 */
	public ResultSetCursor(ResultSet rs, String opt, Context ctx) {
		this(rs, null, null, opt, DBTypes.UNKNOWN, null, null, ctx);
	}

	/**
	 * 用 ResultSet 构建游标，Statement 随游标关闭，Connection 由 @x 控制
	 * @param rs ResultSet 结果集
	 * @param stmt 生成该结果集的 Statement（可为 PreparedStatement 等）
	 * @param con 对应的数据库连接
	 */
	public ResultSetCursor(ResultSet rs, Statement stmt, Connection con) {
		this(rs, stmt, con, null, DBTypes.UNKNOWN, null, null, null);
	}

	/**
	 * 用 ResultSet 构建游标，Statement 随游标关闭，Connection 由 @x 控制
	 * @param rs ResultSet 结果集
	 * @param stmt 生成该结果集的 Statement（可为 PreparedStatement 等）
	 * @param con 对应的数据库连接
	 * @param opt 选项（l/L/d/i/t/u/x）
	 * @param ctx 计算上下文
	 */
	public ResultSetCursor(ResultSet rs, Statement stmt, Connection con, String opt, Context ctx) {
		this(rs, stmt, con, opt, DBTypes.UNKNOWN, null, null, ctx);
	}

	/**
	 * 用 ResultSet 构建游标，可指定 rs 本身无法提供的数据库类型与字符集
	 * @param rs ResultSet 结果集
	 * @param stmt 生成该结果集的 Statement（可为 PreparedStatement 等），可空（从 rs 获取）
	 * @param con 对应的数据库连接，可空（从 stmt 获取）
	 * @param opt 选项（l/L/d/i/t/u/x）
	 * @param dbType 数据库类型，取 DBTypes 常量；传 DBTypes.UNKNOWN 时尝试从 Connection 推断
	 * @param dbCharset 数据库字符集，需做内容转码时传入
	 * @param toCharset 目标字符集，需做内容转码时传入
	 * @param ctx 计算上下文
	 */
	public ResultSetCursor(ResultSet rs, Statement stmt, Connection con, String opt,
			int dbType, String dbCharset, String toCharset, Context ctx) {
		this.rs = rs;
		this.opt = opt;
		this.ctx = ctx;
		this.dbCharset = dbCharset;
		this.toCharset = toCharset;
		this.tranContent = dbCharset != null && toCharset != null;
		this.bb = toCharset == null || toCharset.equalsIgnoreCase(dbCharset) || dbCharset == null;

		init(stmt, con, dbType);
		if (ctx != null) {
			ctx.addResource(this);
		}
	}

	private void init(Statement stmt, Connection con, int dbType) {
		try {
			if (rs == null) {
				throw new RQException("ResultSet is null");
			}

			rsmd = rs.getMetaData();
			if (rsmd == null) {
				throw new RQException("ResultSetMetaData is null");
			}

			try {
				isAccessBug = rs.getType() == ResultSet.TYPE_FORWARD_ONLY;
			} catch (SQLException e) {
				isAccessBug = true;
			}

			this.stmt = stmt;
			this.con = con;
			if (this.stmt == null) {
				try {
					this.stmt = rs.getStatement();
				} catch (Throwable e) {
					this.stmt = null;
				}
			}
			if (this.con == null && this.stmt != null) {
				try {
					this.con = this.stmt.getConnection();
				} catch (Throwable e) {
					this.con = null;
				}
			}

			this.dbType = dbType == DBTypes.UNKNOWN ? detectDBType(this.con) : dbType;

			if (tranContent && (toCharset == null || toCharset.trim().length() == 0)) {
				MessageManager mm = DataSetMessage.get();
				throw new RQException(mm.getMessage("error.toCharset"));
			}

			createDataStruct();

			if (opt != null && opt.indexOf('t') > -1 && opt.indexOf('u') > -1) {
				setPrimaryKeys();
			}
		} catch (RQException re) {
			throw re;
		} catch (Exception e) {
			throw new RQException(e.getMessage(), e);
		}
	}

	private void createDataStruct() throws SQLException {
		int colCount = rsmd.getColumnCount();
		String[] colNames = new String[colCount];
		boolean lowercase = opt != null && opt.indexOf('l') > -1
				|| (opt == null || opt.indexOf('L') == -1) && storesLowerCaseIdentifiers();

		for (int c = 1; c <= colCount; ++c) {
			String cn = rsmd.getColumnLabel(c);
			colNames[c - 1] = lowercase ? cn.toLowerCase() : cn;
		}

		DataStruct ds = new DataStruct(colNames);
		setDataStruct(ds);
		if (opt != null && opt.indexOf('i') > -1 && ds.getFieldCount() == 1) {
			isSingleField = true;
		}
	}

	private boolean storesLowerCaseIdentifiers() {
		if (con == null) {
			return false;
		}
		try {
			DatabaseMetaData dmd = con.getMetaData();
			return dmd != null && dmd.storesLowerCaseIdentifiers();
		} catch (Throwable e) {
			return false;
		}
	}

	private void setPrimaryKeys() {
		if (con == null) {
			return;
		}

		ResultSet pkRs = null;
		try {
			DatabaseMetaData dmd = con.getMetaData();
			if (dmd == null) {
				return;
			}

			String catalog = null;
			String schema = null;
			String tableName = null;
			try {
				catalog = rsmd.getCatalogName(1);
			} catch (Exception e) {
			}
			try {
				schema = rsmd.getSchemaName(1);
			} catch (Exception e) {
			}
			try {
				tableName = rsmd.getTableName(1);
			} catch (Exception e) {
			}
			if (catalog == null || catalog.trim().length() == 0) {
				catalog = con.getCatalog();
			}
			if (tableName == null || tableName.trim().length() == 0) {
				return;
			}

			pkRs = dmd.getPrimaryKeys(catalog, schema, tableName);
			ArrayList<String> nameList = new ArrayList<String>();
			while (pkRs.next()) {
				String keyName = pkRs.getString("COLUMN_NAME");
				if (keyName != null && keyName.trim().length() > 0) {
					nameList.add(keyName);
				}
			}
			if (nameList.size() > 0) {
				dataStruct.setPrimary(nameList.toArray(new String[nameList.size()]));
			}
		} catch (Exception e) {
			// 主键信息不可用时忽略，不影响游标取数
		} finally {
			if (pkRs != null) {
				try {
					pkRs.close();
				} catch (Exception e) {
				}
			}
		}
	}

	private static int detectDBType(Connection con) {
		if (con == null) {
			return DBTypes.UNKNOWN;
		}
		try {
			DatabaseMetaData dmd = con.getMetaData();
			if (dmd == null) {
				return DBTypes.UNKNOWN;
			}
			return getDBTypeByProduct(dmd.getDatabaseProductName());
		} catch (Throwable e) {
			return DBTypes.UNKNOWN;
		}
	}

	private static int getDBTypeByProduct(String name) {
		if (name == null) {
			return DBTypes.UNKNOWN;
		}
		name = name.toLowerCase();

		if (name.indexOf("oceanbase") >= 0 && name.indexOf("oracle") >= 0)
			return DBTypes.OCEANBASE_ORACLE;
		if (name.indexOf("oceanbase") >= 0 && name.indexOf("mysql") >= 0)
			return DBTypes.OCEANBASE_MYSQL;
		if (name.indexOf("oceanbase") >= 0)
			return DBTypes.OCEANBASE_MYSQL;
		if (name.indexOf("polardb") >= 0)
			return DBTypes.POLARDB_POSTGRESQL;

		if (name.indexOf("oracle") >= 0)
			return DBTypes.ORACLE;
		if (name.indexOf("sqlserver") >= 0 || name.indexOf("microsoft") >= 0)
			return DBTypes.SQLSVR;
		if (name.indexOf("sybase") >= 0 || name.indexOf("jconn") >= 0)
			return DBTypes.SYBASE;
		if (name.indexOf("sqlanywhere") >= 0 || name.indexOf("anywhere") >= 0)
			return DBTypes.SQLANY;
		if (name.indexOf("foxpro") >= 0 || name.indexOf("vfp") >= 0)
			return DBTypes.FOXPRO;
		if (name.indexOf("access") >= 0)
			return DBTypes.ACCESS;
		if (name.indexOf("foxbas") >= 0 || name.indexOf("foxbase") >= 0)
			return DBTypes.FOXBAS;
		if (name.indexOf("db2") >= 0)
			return DBTypes.DB2;
		if (name.indexOf("mysql") >= 0)
			return DBTypes.MYSQL;
		if (name.indexOf("kingbase") >= 0)
			return DBTypes.KINGBASE;
		if (name.indexOf("derby") >= 0)
			return DBTypes.DERBY;
		if (name.indexOf("hsql") >= 0 || name.indexOf("hsqldb") >= 0)
			return DBTypes.HSQL;
		if (name.indexOf("teradata") >= 0)
			return DBTypes.TERADATA;
		if (name.indexOf("postgres") >= 0 || name.indexOf("postgresql") >= 0)
			return DBTypes.POSTGRES;
		if (name.indexOf("opengauss") >= 0)
			return DBTypes.OPENGAUSS;
		if (name.indexOf("hive") >= 0)
			return DBTypes.HIVE;
		if (name.indexOf("greenplum") >= 0)
			return DBTypes.GREENPLUM;
		if (name.indexOf("clickhouse") >= 0)
			return DBTypes.CLICKHOUSE;
		if (name.indexOf("doris") >= 0)
			return DBTypes.DORIS;
		if (name.indexOf("sparksql") >= 0 || name.indexOf("spark") >= 0)
			return DBTypes.SPARKSQL;
		if (name.indexOf("dbone") >= 0 || name.indexOf("db_one") >= 0)
			return DBTypes.DBONE;
		if (name.indexOf("dameng") >= 0 || name.indexOf("dm.jdbc") >= 0)
			return DBTypes.DAMENG;
		if (name.indexOf("duckdb") >= 0)
			return DBTypes.DUCKDB;
		if (name.indexOf("bigquery") >= 0 || name.indexOf("google") >= 0)
			return DBTypes.BIGQUERY;
		if (name.indexOf("snowflake") >= 0)
			return DBTypes.SNOWFLAKE;
		if (name.indexOf("essbase") >= 0)
			return DBTypes.ESSBASE;
		if (name.indexOf("informix") >= 0)
			return DBTypes.INFMIX;

		return DBTypes.UNKNOWN;
	}

	/**
	 * 跳过指定条数的数据
	 * @param n 数量
	 * @return long 实际跳过的条数
	 */
	protected long skipOver(long n) {
		if (rs == null || n == 0) {
			return 0;
		}

		long count = n;
		try {
			while (n > 0 && (isAccessBug || !rs.isLast()) && rs.next()) {
				n--;
			}
		} catch (SQLException e) {
			throw new RQException(e.getMessage(), e);
		}

		return count - n;
	}

	/**
	 * 读取指定条数的记录返回
	 * @param n 数量
	 * @return Sequence
	 */
	protected Sequence get(int n) {
		if (rs == null || n < 1) {
			return null;
		}

		Table table;
		if (n > INITSIZE) {
			table = new Table(dataStruct, INITSIZE);
		} else {
			table = new Table(dataStruct, n);
		}

		try {
			int colCount = rsmd.getColumnCount();
			while (n > 0 && (isAccessBug || !rs.isLast()) && rs.next()
					&& (isAccessBug || !rs.isAfterLast())) {
				n--;
				get(table, colCount);
			}
		} catch (Exception e) {
			e.printStackTrace();
		}

		if (table.length() > 0) {
			if (isSingleField) {
				return table.fieldValues(0);
			} else {
				return table;
			}
		} else {
			return null;
		}
	}

	private void get(Table table, int colCount) throws SQLException {
		BaseRecord record = table.newLast();
		for (int n = 1; n <= colCount; ++n) {
			int type = 0;
			if (dbType == DBTypes.ORACLE) {
				type = rsmd.getColumnType(n);
			}
			try {
				Object obj = DatabaseUtil.tranData(type, dbType, rs, n,
						tranContent, dbCharset, toCharset, bb, opt);
				record.set(n - 1, obj);
			} catch (Exception e) {
				e.printStackTrace();
			}
		}
	}

	/**
	 * 关闭游标，同时关闭 ResultSet 与 Statement；@x 时一并关闭 Connection
	 */
	public synchronized void close() {
		super.close();

		if (ctx != null) {
			ctx.removeResource(this);
		}

		Exception error = null;
		if (rs != null) {
			try {
				rs.close();
			} catch (Exception e) {
				error = e;
			}
		}
		if (stmt != null) {
			try {
				stmt.close();
			} catch (Exception e) {
				if (error == null) {
					error = e;
				}
			}
		}
		if (opt != null && opt.indexOf('x') > -1 && con != null) {
			try {
				con.close();
			} catch (Exception e) {
				if (error == null) {
					error = e;
				}
			}
		}
		rs = null;
		rsmd = null;
		stmt = null;
		con = null;
		// 保留数据结构，用于结果集为空时可以取到数据结构

		if (error != null) {
			throw new RQException(error.getMessage(), error);
		}
	}

	protected void finalize() throws Throwable {
		close();
	}

	/**
	 * 重置游标。ResultSet 无法重新执行 SQL，仅当其可滚动时才能回到首条记录之前
	 * @return 返回是否成功，true：游标可以从头重新取数，false：不可以从头重新取数
	 */
	public boolean reset() {
		ResultSet current = rs;
		if (current == null) {
			return false;
		}
		try {
			if (current.getType() == ResultSet.TYPE_FORWARD_ONLY) {
				return false;
			}
			super.close();
			current.beforeFirst();
			return true;
		} catch (SQLException e) {
			return false;
		}
	}
}
