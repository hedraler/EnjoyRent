package com.enjoyrent.promotion.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.List;

/** No caller-supplied coordinates, URLs, provider keys, prices or property names. */
public final class CommuteContracts {
    private CommuteContracts() {}

    public record Query(
            @NotNull @Pattern(regexp="[\\p{IsHan}A-Za-z0-9()（）·-]{2,26}") String name,
            @NotNull @Pattern(regexp="(?:[\\p{IsHan}]{1,6}区)?") String district) {}
    public record Choice(String id,String name,String district) {}
    public record Places(String status,List<Choice> choices) {}
    public record Origin(@Positive long unitId, @PositiveOrZero long revision,
                         @NotNull @Pattern(regexp="hz-[1-9][0-9]{0,18}-v[0-9]{1,19}") String publicPlaceId) {}
    public record Request(@Valid @NotNull Query destination,
                          @NotNull @Pattern(regexp="[A-Za-z0-9]{5,32}") String selected,
                          @NotNull LocalDate day,
                          @NotNull @Pattern(regexp="(?:[01][0-9]|2[0-3]):[0-5][0-9]") String departure,
                          @NotNull @Pattern(regexp="fast|walk|changes|subway") String strategy,
                          boolean metro, @NotNull @Size(min=1,max=3) List<@Valid @NotNull Origin> origins,
                          @Min(1) @Max(30000) Integer limitSeconds, Boolean checkAll,
                          @Min(0) @Max(10) Integer maxTransfers,
                          @Min(0) @Max(20000) Integer maxWalkMeters,
                          @Min(0) @Max(7200) Integer maxWalkSeconds,
                          @Min(1) @Max(99) Integer metroLine) {
        public Request {
            checkAll = Boolean.TRUE.equals(checkAll);
        }

        public Request(Query destination, String selected, LocalDate day, String departure,
                       String strategy, boolean metro, List<Origin> origins, Integer limitSeconds, Boolean checkAll) {
            this(destination, selected, day, departure, strategy, metro, origins, limitSeconds, checkAll,
                    null, null, null, null);
        }

        // Old clients can omit the cap. Only the agent decides which cards to show.
        public Request(Query destination, String selected, LocalDate day, String departure,
                       String strategy, boolean metro, List<Origin> origins, Integer limitSeconds) {
            this(destination, selected, day, departure, strategy, metro, origins, limitSeconds, false);
        }
        public Request(Query destination, String selected, LocalDate day, String departure,
                       String strategy, boolean metro, List<Origin> origins) {
            this(destination, selected, day, departure, strategy, metro, origins, null);
        }
    }
    public record Leg(String mode, Integer seconds, Integer meters, String line, String direction,
                      String board, String alight, Integer stops) {}
    public record Route(int seconds, Integer meters, int transfers, List<Leg> legs) {}
    public record Estimate(long unitId,long revision,String status,Route route) {}
    public record Estimates(String checkedAt, List<Estimate> items) {}
}
