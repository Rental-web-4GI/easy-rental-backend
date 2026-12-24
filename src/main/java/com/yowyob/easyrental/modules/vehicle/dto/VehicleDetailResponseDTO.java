package com.yowyob.easyrental.modules.vehicle.dto;

import com.yowyob.easyrental.modules.pricing.domain.PricingEntity;
import com.yowyob.easyrental.modules.review.dto.ReviewResponseDTO;
import com.yowyob.easyrental.modules.schedule.domain.ScheduleEntity;
import java.util.List;

public record VehicleDetailResponseDTO(
    VehicleResponseDTO vehicle,
    PricingEntity pricing,
    List<ScheduleEntity> schedule,
    Double rating,
    List<ReviewResponseDTO> reviews,
    Boolean isDriverBookingRequired
) {

    /** Vue publique : voir {@link VehicleResponseDTO#toPublicView()}. */
    public VehicleDetailResponseDTO toPublicView() {
        return new VehicleDetailResponseDTO(
            vehicle != null ? vehicle.toPublicView() : null, pricing, schedule, rating, reviews,
            isDriverBookingRequired);
    }
}
