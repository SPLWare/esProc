package com.scudata.expression.fn;

import com.scudata.common.MessageManager;
import com.scudata.common.RQException;
import com.scudata.dm.Context;
import com.scudata.expression.Function;
import com.scudata.expression.IParam;
import com.scudata.resources.EngineMessage;
import com.scudata.util.Variant;

/**
 * 对应数据库nullif函数
 * nullif(x,y) if(x==y,null,x)，y缺省是""
 * @author RunQian
 *
 */
public class NullIf extends Function {
	/**
	 * 检查表达式的有效性，无效则抛出异常
	 */
	public void checkValidity() {
		if (param == null) {
			MessageManager mm = EngineMessage.get();
			throw new RQException("nullif" + mm.getMessage("function.missingParam"));
		}
	}

	public Object calculate(Context ctx) {
		IParam param = this.param;
		if (param.isLeaf()) {
			Object o1 = param.getLeafExpression().calculate(ctx);
			if (o1 instanceof String && ((String)o1).length() == 0) {
				return null;
			} else {
				return o1;
			}
		} else if (param.getSubSize() == 2) {
			IParam sub0 = param.getSub(0);
			IParam sub1 = param.getSub(1);
			if (sub0 == null || sub1 == null) {
				MessageManager mm = EngineMessage.get();
				throw new RQException("nullif" + mm.getMessage("function.invalidParam"));
			}
			
			Object o1 = sub0.getLeafExpression().calculate(ctx);
			Object o2 = sub1.getLeafExpression().calculate(ctx);

			if (Variant.isEquals(o1, o2)) {
				return null;
			} else {
				return o1;
			}
		} else {
			MessageManager mm = EngineMessage.get();
			throw new RQException("nullif" + mm.getMessage("function.invalidParam"));
		}
	}
}
