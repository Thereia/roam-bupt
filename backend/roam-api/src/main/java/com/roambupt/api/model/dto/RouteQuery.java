package com.roambupt.api.model.dto;

import java.util.List;

/**
 * 寻路入参。
 *
 * @param mode       代价口径：DISTANCE / TIME / MIXED，缺省 MIXED
 * @param travelMode 交通方式：WALK / BIKE / MIXED，缺省 MIXED（允许按代价混用步行与骑行）
 */
public record RouteQuery(List<RouteStopRequest> stops, String mode, String travelMode) {

    /** 不带交通方式的旧调用方：等价于缺省 MIXED。 */
    public RouteQuery(List<RouteStopRequest> stops, String mode) {
        this(stops, mode, null);
    }
}
