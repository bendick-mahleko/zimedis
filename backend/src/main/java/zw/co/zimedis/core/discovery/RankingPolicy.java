package zw.co.zimedis.core.discovery;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.List;

import zw.co.zimedis.core.directory.DirectoryPolicy.Freshness;

final class RankingPolicy {
    static final String VERSION = "1.0";
    private static final double DISTANCE_BOUND_KM = 50;

    private RankingPolicy() {}

    static Score score(DiscoveryController.Listing listing, DiscoveryController.PriceDetail quote,
                       BigDecimal priceBound, List<DiscoveryController.AidDetail> matchingAid,
                       DiscoveryController.Weights weights) {
        Double price = null;
        if (quote != null && priceBound != null && quote.freshness() == Freshness.CURRENT) {
            price = 1 - Math.min(1, quote.price().amount().divide(priceBound, MathContext.DECIMAL64).doubleValue());
        }
        Double distance = listing.offering().distanceKm();
        Component distanceScore = component("Distance", weights.distance(),
            distance == null ? null : 1 - Math.min(1, distance / DISTANCE_BOUND_KM));
        Double aidScore = null;
        if (matchingAid.size() == 1 && matchingAid.getFirst().freshness() == Freshness.CURRENT) {
            aidScore = switch (matchingAid.getFirst().aid().acceptance()) {
                case "FULL" -> 1.0;
                case "PARTIAL" -> 0.5;
                case "NOT_ACCEPTED" -> 0.0;
                default -> null;
            };
        }
        var components = List.of(
            component("Availability", weights.availability(), null),
            component("Price", weights.price(), price),
            distanceScore,
            component("Medical aid", weights.aid(), aidScore),
            component("Accessibility", weights.accessibility(),
                listing.offering().accessibility().isEmpty() ? null : 1.0));
        return new Score(components.stream().mapToDouble(Component::points).sum(),
            (int) components.stream().filter(Component::known).count(), components);
    }

    private static Component component(String label, int weight, Double value) {
        return new Component(label, weight, value == null ? 0 : weight * value, value != null);
    }

    record Component(String label, int weight, double points, boolean known) {}
    record Score(double total, int known, List<Component> components) {}
}
