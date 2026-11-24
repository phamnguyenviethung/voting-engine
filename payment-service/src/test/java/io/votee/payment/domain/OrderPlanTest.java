package io.votee.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.votee.payment.domain.model.OrderPlan;
import io.votee.payment.domain.model.OrderState;
import io.votee.payment.domain.model.ProviderEventType;

class OrderPlanTest {
    record Outcome(OrderState state, int confirmations, int debts) {}

    /** Applies events in order the way ProviderEventService does. */
    static Outcome run(List<ProviderEventType> events) {
        OrderState state = OrderState.PENDING;
        int confirmations = 0;
        int debts = 0;
        for (ProviderEventType e : events) {
            var plan = OrderPlan.of(state, e);
            if (plan.isEmpty()) continue;
            state = plan.get().next();
            if (plan.get().confirmsPayment()) confirmations++;
            if (plan.get().opensDebt()) debts++;
        }
        return new Outcome(state, confirmations, debts);
    }

    static void permutations(List<ProviderEventType> rest, List<ProviderEventType> chosen, List<List<ProviderEventType>> out) {
        if (rest.isEmpty()) {
            out.add(List.copyOf(chosen));
            return;
        }
        for (int i = 0; i < rest.size(); i++) {
            var next = new ArrayList<>(rest);
            var e = next.remove(i);
            chosen.add(e);
            permutations(next, chosen, out);
            chosen.removeLast();
        }
    }

    @Test
    void successConfirmsOnceAndFailureAfterSuccessIsIgnored() {
        assertThat(run(List.of(ProviderEventType.SUCCEEDED))).isEqualTo(new Outcome(OrderState.PAID, 1, 0));
        assertThat(run(List.of(ProviderEventType.SUCCEEDED, ProviderEventType.SUCCEEDED, ProviderEventType.FAILED)))
                .isEqualTo(new Outcome(OrderState.PAID, 1, 0));
        assertThat(run(List.of(ProviderEventType.FAILED))).isEqualTo(new Outcome(OrderState.FAILED, 0, 0));
    }

    @Test
    void aSuccessRepairsAStaleFailure() {
        assertThat(run(List.of(ProviderEventType.FAILED, ProviderEventType.SUCCEEDED))).isEqualTo(new Outcome(OrderState.PAID, 1, 0));
    }

    @Test
    void aDisputeBeforeTheSuccessConfirmsFirst() {
        assertThat(run(List.of(ProviderEventType.DISPUTED))).isEqualTo(new Outcome(OrderState.DISPUTED, 1, 1));
        assertThat(run(List.of(ProviderEventType.SUCCEEDED, ProviderEventType.DISPUTED))).isEqualTo(new Outcome(OrderState.DISPUTED, 1, 1));
    }

    /** Whatever the arrival order of success, failure and dispute, with duplicates, the end state is the same. */
    @Test
    void anyArrivalOrderConvergesToTheSameOutcome() {
        var all = List.of(ProviderEventType.SUCCEEDED, ProviderEventType.SUCCEEDED, ProviderEventType.FAILED,
                ProviderEventType.DISPUTED, ProviderEventType.DISPUTED);
        List<List<ProviderEventType>> orders = new ArrayList<>();
        permutations(all, new ArrayList<>(), orders);
        assertThat(orders).hasSizeGreaterThan(100);
        for (var order : orders) {
            assertThat(run(order)).as(order.toString()).isEqualTo(new Outcome(OrderState.DISPUTED, 1, 1));
        }

        var noDispute = List.of(ProviderEventType.SUCCEEDED, ProviderEventType.FAILED, ProviderEventType.SUCCEEDED);
        orders.clear();
        permutations(noDispute, new ArrayList<>(), orders);
        for (var order : orders) {
            assertThat(run(order)).as(order.toString()).isEqualTo(new Outcome(OrderState.PAID, 1, 0));
        }
    }

    @Test
    void settledStatesNeverMoveBackwards() {
        assertThat(OrderPlan.of(OrderState.DISPUTED, ProviderEventType.SUCCEEDED)).isEmpty();
        assertThat(OrderPlan.of(OrderState.DISPUTED, ProviderEventType.FAILED)).isEmpty();
        assertThat(OrderPlan.of(OrderState.REFUNDED, ProviderEventType.SUCCEEDED)).isEmpty();
        assertThat(OrderPlan.of(OrderState.PAID, ProviderEventType.FAILED)).isEmpty();
        // a chargeback after a credit refund is still a chargeback
        assertThat(OrderPlan.of(OrderState.REFUNDED, ProviderEventType.DISPUTED)).hasValueSatisfying(p -> {
            assertThat(p.next()).isEqualTo(OrderState.DISPUTED);
            assertThat(p.confirmsPayment()).isFalse();
            assertThat(p.opensDebt()).isTrue();
        });
    }
}
