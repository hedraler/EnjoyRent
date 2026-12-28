package com.enjoyrent.common.business;

import com.enjoyrent.transport.Inventory.Listing;
import java.math.BigDecimal;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

/** Shared whitelist for the Agent's authoritative view and the search projection. */
public final class PublicRental {
    private PublicRental() {}

    public record Unit(long propertyId, long unitId, long revision, String title, String unitName,
                       String city, String district, String community, String rentalMode,
                       long monthlyRentFen, BigDecimal area, String facing, Boolean bath,
                       String description, Long photoFileId,
                       @JsonInclude(JsonInclude.Include.NON_NULL) RentalAttributes attributes) {}

    public static Map<Long,Unit> available(ObjectMapper json,Listing home,Collection<Long> ids){
        if(!home.visible())return Map.of();
        Map<Long,Unit> result=new LinkedHashMap<>();
        var doc=json.readTree(home.snapshot());
        var input=doc.path("input");
        for(var item:doc.path("units")){
            long id=item.path("id").asLong();
            if(!ids.contains(id) || home.occupied().contains(id))continue;
            var details=item.path("details");
            var photos=details.path("photoFileIds");
            if(photos.isEmpty())photos=input.path("photoFileIds");
            String description=details.path("description").asString("");
            if(description.isBlank())description=input.path("description").asString("");
            String bath=details.path("toilet").asString(null);
            var unit=new Unit(home.id(),id,home.version(),input.path("title").asString(),item.path("name").asString(),
                    input.path("city").asString(),input.path("district").asString(),input.path("community").asString(),
                    home.rentalMode(),item.path("monthlyRentFen").asLong(),item.path("area").decimalValue(),
                    details.path("orientation").asString(null),bath==null?null:"PRIVATE".equals(bath),description,
                    photos.isEmpty()?null:photos.get(0).asLong(),
                    RentalAttributes.read(details.path("attributes")));
            if(result.put(id,unit)!=null)throw new IllegalStateException("公开快照单元重复");
        }
        return result;
    }
}
