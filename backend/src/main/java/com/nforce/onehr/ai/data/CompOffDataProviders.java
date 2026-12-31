package com.nforce.onehr.ai.data;

import com.nforce.onehr.ai.contract.AssistantRequestContext;
import com.nforce.onehr.dto.compoff.CompOffDtos.BalanceDto;
import com.nforce.onehr.dto.compoff.CompOffDtos.CreditDto;
import com.nforce.onehr.dto.compoff.CompOffDtos.MyCompOff;
import com.nforce.onehr.service.CompOffService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;

/** The caller's own Comp-Off balance and credits. */
public final class CompOffDataProviders {

    private CompOffDataProviders() {}

    @Component
    @RequiredArgsConstructor
    public static class MyCompOffBalance implements AssistantDataProvider {

        private static final int MAX_ROWS = 5;

        private final CompOffService compOffService;

        @Override public String id() { return "comp-off.my-balance"; }
        @Override public DataScope scope() { return DataScope.SELF; }
        @Override public String title() { return "Your Comp-Off balance and credits"; }
        @Override public Set<String> authorities() { return EVERYONE; }
        @Override public Set<String> modules() { return Set.of("comp-off", "leave-balances"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            MyCompOff mine = compOffService.mine(context.getActorEmail());
            if (mine == null) return Optional.empty();
            boolean enabled = mine.policy() != null && mine.policy().compOffEnabled();
            if (mine.credits().isEmpty()) {
                return Optional.of(enabled ? "You have no Comp-Off credits: 0 day(s) available."
                        : "Comp-Off is not switched on in your organisation's policy, and you have no Comp-Off credits.");
            }
            BalanceDto b = mine.balance();
            String header = ("%sComp-Off: %s day(s) available, %s pending approval, %s earned, %s used, %s expired.\n").formatted(
                    enabled ? "" : "Comp-Off is not switched on in your organisation's policy at the moment. ",
                    days(b.available()), days(b.pending()), days(b.earned()), days(b.utilized()), days(b.expired()));
            return Optional.of(header + LiveDataText.cappedList(mine.credits(), MAX_ROWS, "Comp-Off credit(s)", "most recent",
                    MyCompOffBalance::line));
        }

        private static String line(CreditDto c) {
            return "%s%s day(s), %s, %s remaining%s".formatted(
                    c.workDate() != null ? "worked " + c.workDate() + ": " : "",
                    days(c.creditDays()), String.valueOf(c.status()).toLowerCase().replace('_', ' '), days(c.remainingDays()),
                    c.expiresOn() != null ? ", expires " + c.expiresOn() : "");
        }

        private static String days(BigDecimal value) {
            return value == null || value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
        }
    }
}
