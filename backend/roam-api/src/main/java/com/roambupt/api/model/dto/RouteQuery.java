package com.roambupt.api.model.dto;

import java.util.List;

/**
 * 寻路入参。
 *
 * @param mode       代价口径：DISTANCE / TIME / MIXED，缺省 MIXED
 * @param travelMode 交通方式：WALK / BIKE / MIXED，缺省 MIXED（允许按代价混用步行与骑行）
 * @param order      访问顺序：GIVEN（缺省，按用户给定顺序）/ OPTIMIZED（按最短路重排）
 */
public record RouteQuery(List<RouteStopRequest> stops, String mode, String travelMode, String order) {

    /** 不带交通方式与访问顺序的旧调用方：等价于缺省 MIXED / GIVEN。 */
    public RouteQuery(List<RouteStopRequest> stops, String mode) {
        this(stops, mode, null, null);
    }

    /** 不带访问顺序的调用方：等价于缺省 GIVEN。 */
    public RouteQuery(List<RouteStopRequest> stops, String mode, String travelMode) {
        this(stops, mode, travelMode, null);
    }
}
