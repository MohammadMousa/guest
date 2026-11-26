package com.guest.report;

import com.guest.auth.CurrentUser;
import com.guest.auth.Permission;
import com.guest.auth.Requires;
import java.time.LocalDate;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
class ReportController {
    private final DashboardService dashboard;
    private final ReportService reports;
    private final ReportRepository repository;

    ReportController(DashboardService dashboard, ReportService reports, ReportRepository repository) {
        this.dashboard = dashboard;
        this.reports = reports;
        this.repository = repository;
    }

    /** Everyone gets the counts; guest names and payment alerts depend on the role. No money amounts. */
    @Requires(Permission.VIEW_OPERATIONS)
    @GetMapping("/api/dashboard")
    DashboardService.Dashboard dashboard(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user) {
        return dashboard.today(user.role().permissions());
    }

    @Requires(Permission.VIEW_REPORTS)
    @GetMapping("/api/reports/financial")
    FinancialReport financial(@RequestParam(required = false) LocalDate from,
                              @RequestParam(required = false) LocalDate to) {
        return reports.financial(from, to);
    }

    /** The stays behind the revenue figure. */
    @Requires(Permission.VIEW_REPORTS)
    @GetMapping("/api/reports/completed-stays")
    List<ReportService.Stay> completedStays(@RequestParam(required = false) LocalDate from,
                                                        @RequestParam(required = false) LocalDate to) {
        return reports.completedStays(from, to);
    }

    /** The reservations behind the balance figures, as they stand now. */
    @Requires(Permission.VIEW_REPORTS)
    @GetMapping("/api/reports/balances")
    List<ReportRepository.BalanceRow> balances() {
        return repository.openBalances();
    }
}
