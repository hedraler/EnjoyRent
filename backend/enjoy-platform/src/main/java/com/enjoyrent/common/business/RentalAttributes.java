package com.enjoyrent.common.business;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * Optional, reviewed owner declarations for a single rentable unit.
 * Null is unknown. No data is derived from titles, descriptions or sibling rooms.
 * Subjective qualities are declarations, never measurements.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RentalAttributes(
        @Min(1) @Max(9) Integer rooms, @Min(0) @Max(4) Integer halls,
        PetPolicy petPolicy, Boolean desk, Boolean light, Boolean lift, Boolean metro,
        Boolean green, Boolean quiet, Boolean balcony) {

    public enum PetPolicy { CAT_ALLOWED, NO_CATS, NO_PETS }

    private static final Set<String> FIELDS = Set.of(
            "rooms", "halls", "petPolicy", "desk", "light", "lift", "metro", "green", "quiet", "balcony");

    public RentalAttributes {
        if (rooms != null && (rooms < 1 || rooms > 9) || halls != null && (halls < 0 || halls > 4))
            throw new IllegalArgumentException("户型超出可选范围");
    }

    /** Reject numeric coercion of booleans and enum ordinals on both JSON paths. */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static RentalAttributes read(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        if (!node.isObject() || !FIELDS.containsAll(node.propertyNames()))
            throw new IllegalArgumentException("出租单元属性不合法");
        JsonNode pet = node.path("petPolicy");
        PetPolicy policy = null;
        if (!pet.isMissingNode() && !pet.isNull()) {
            if (!pet.isString()) throw new IllegalArgumentException("养宠政策不合法");
            policy = PetPolicy.valueOf(pet.asString());
        }
        return new RentalAttributes(
                count(node.path("rooms")), count(node.path("halls")), policy,
                flag(node.path("desk")), flag(node.path("light")), flag(node.path("lift")),
                flag(node.path("metro")), flag(node.path("green")), flag(node.path("quiet")),
                flag(node.path("balcony")));
    }

    private static Integer count(JsonNode field) {
        if (field.isMissingNode() || field.isNull()) return null;
        if (!field.isIntegralNumber() || !field.canConvertToInt())
            throw new IllegalArgumentException("户型请填写整数");
        return field.intValue();
    }

    private static Boolean flag(JsonNode field) {
        if (field.isMissingNode() || field.isNull()) return null;
        if (!field.isBoolean()) throw new IllegalArgumentException("配套请选择是或否");
        return field.booleanValue();
    }
}
