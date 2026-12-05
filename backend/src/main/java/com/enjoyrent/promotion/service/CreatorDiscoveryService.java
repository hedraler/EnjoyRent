package com.enjoyrent.promotion.service;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.CreatorDiscoveryContracts.*;
import com.enjoyrent.promotion.mapper.CreatorDiscoveryMapper;
import com.enjoyrent.promotion.model.CreatorDiscoveryQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 只读推荐池，候选资格与现有合作服务一致，提交时由 CooperationService 加锁复核。 */
@Service @RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class CreatorDiscoveryService {
    private final CreatorDiscoveryMapper mapper;
    private final ObjectMapper json;

    public PageResult<Property> find(BusinessActor actor, String city, String district, String mode,
            Long minRentFen, Long maxRentFen, String keyword, boolean includePast, String sort, int page, int size) {
        actor.require("CREATOR");
        PageResult.validate(page, size);
        var query = query(actor, city, district, mode, minRentFen, maxRentFen, keyword, includePast, sort);
        long total = mapper.count(query);
        var ids = mapper.ids(query, size, (page - 1) * size);
        return new PageResult<>(assemble(query, ids), page, size, total);
    }

    public Property detail(BusinessActor actor, long id, boolean includePast) {
        actor.require("CREATOR");
        if (id <= 0) throw missing();
        var results = assemble(query(actor, "", "", "", null, null, "", includePast, "recommended"), List.of(id));
        if (results.isEmpty()) throw missing();
        return results.getFirst();
    }

    public List<Region> regions(BusinessActor actor, boolean includePast) {
        actor.require("CREATOR");
        return mapper.regions(query(actor, "", "", "", null, null, "", includePast, "recommended"));
    }

    private CreatorDiscoveryQuery query(BusinessActor actor, String city, String district, String mode,
            Long min, Long max, String keyword, boolean includePast, String sort) {
        if (city == null || district == null || keyword == null || city.length() > 50
                || district.length() > 50 || keyword.length() > 100
                || mode == null || !Set.of("", "WHOLE", "ROOM").contains(mode)
                || sort == null || !Set.of("recommended", "updated", "rent").contains(sort)) throw bad("筛选条件不合法");
        if ((min != null && (min < 0 || min > 100000000))
                || (max != null && (max < 0 || max > 100000000))
                || (min != null && max != null && min > max)) throw bad("租金范围不合法");
        return new CreatorDiscoveryQuery(actor.userId(), city.trim().replaceFirst("市$", ""), district.trim(), mode,
                min, max, keyword.trim(), includePast, sort, Instant.now());
    }

    private List<Property> assemble(CreatorDiscoveryQuery query, List<Long> ids) {
        if (ids.isEmpty()) return List.of();
        var units = mapper.units(query, ids).stream().collect(Collectors.groupingBy(
                row -> row.getPropertyId(), LinkedHashMap::new, Collectors.mapping(row ->
                    new Unit(row.getUnitId(), row.getName(), row.getArea(), row.getMonthlyRentFen(), row.isPreviouslyCooperated()), Collectors.toList())));
        // 先验证资格，详情请求无可用对象时不读取或返回私有房源资料。
        if (units.isEmpty()) return List.of();
        var properties = mapper.properties(new ArrayList<>(units.keySet()));
        Map<Long, List<Long>> photos = new HashMap<>();
        for (var row : properties) {
            List<Long> values = new ArrayList<>();
            for (var item : json.readTree(row.getPhotoIdsJson())) if (item.asLong() > 0) values.add(item.asLong());
            photos.put(row.getPropertyId(), values.stream().distinct().limit(10).toList());
        }
        var photoIds = photos.values().stream().flatMap(Collection::stream).distinct().toList();
        Set<Long> publicPhotos = photoIds.isEmpty() ? Set.of() : new HashSet<>(mapper.publicPhotos(photoIds));
        var byId = properties.stream().collect(Collectors.toMap(row -> row.getPropertyId(), row ->
                new Property(row.getPropertyId(), row.getTitle(), row.getCity(), row.getDistrict(), row.getCommunity(),
                    row.getRentalMode(), photos.get(row.getPropertyId()).stream().filter(publicPhotos::contains).toList(),
                    row.getOwnerName(), row.getUpdatedAt(), units.get(row.getPropertyId()))));
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }
}
