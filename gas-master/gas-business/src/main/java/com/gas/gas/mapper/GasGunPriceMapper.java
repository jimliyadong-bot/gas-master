package com.gas.gas.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;
import com.gas.gas.domain.GasGunPrice;

/**
 * 枪价 数据层
 *
 * @author gas
 */
public interface GasGunPriceMapper
{
    /**
     * 查询枪价列表（联查枪/站点/采购商）
     */
    public List<GasGunPrice> selectPriceList(GasGunPrice price);

    /**
     * 根据ID查询枪价
     */
    public GasGunPrice selectPriceById(Long priceId);

    public GasGunPrice selectPriceByIdForUpdate(Long priceId);

    /** 取得最新两条价格的当前版本；调用前必须已锁定枪主表。 */
    public List<GasGunPrice> selectLatestPricesForUpdate(Long gunId);

    /** 只关闭已验证的开口记录，禁止关闭另一条新价格。 */
    public int closePrice(@Param("priceId") Long priceId, @Param("effectiveTo") String effectiveTo);

    public int reopenPrice(@Param("priceId") Long priceId, @Param("effectiveTo") String effectiveTo);

    /**
     * 查询枪当前生效价格（from <= now < to 或 to 为空）
     */
    public GasGunPrice selectCurrentPriceByGunId(Long gunId);

    /**
     * 新增枪价
     */
    public int insertPrice(GasGunPrice price);

    /**
     * 批量删除枪价（物理删除，用于删枪联动或录错清理）
     */
    public int deletePriceByIds(Long[] priceIds);

    /**
     * 删除枪的全部价格记录（删枪联动）
     */
    public int deletePriceByGunIds(Long[] gunIds);
}
