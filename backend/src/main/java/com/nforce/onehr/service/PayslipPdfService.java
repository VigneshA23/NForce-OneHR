package com.nforce.onehr.service;

import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfTemplate;
import com.lowagie.text.pdf.PdfWriter;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * US-C12 — renders one payslip to a PDF. Pure rendering: it takes an already-assembled {@link
 * PayslipPdfModel} (built by {@link PayslipService} from {@code Payslip}/{@code PayslipLineItem}
 * rows) and knows nothing about JPA or who is allowed to see it — that is {@link PayslipAccessPolicy}.
 *
 * <p>Layout follows the company's standard payslip template: "PAYSLIP MON YYYY" title with the
 * company block and logo, employee name over a dark rule, a label/value identity grid, a
 * "SALARY DETAILS" days grid, then Earnings (A) beside Contributions (B) and Taxes &amp;
 * Deductions (C) with Amount/YTD columns, a shaded "Net Salary Payable (A - B - C)" box, and the
 * currency note and footer.
 *
 * <p>Contributions (B) are the employee's own statutory contributions (PF / ESI / VPF) — those
 * deduction lines are lifted out of the deductions list so B + C still equals total deductions.
 * Employer-side contributions (the optional "Include employer contributions" setting) are never
 * part of the A - B - C formula; when enabled they print as a separate informational block.
 */
@Service
public class PayslipPdfService {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter PERIOD_IN = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter PERIOD_OUT = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);

    private static final Color INK = new Color(0x1f, 0x1f, 0x1f);
    private static final Color MUTED = new Color(0x6b, 0x6b, 0x6b);
    private static final Color PERIOD_GREY = new Color(0x4d, 0x4d, 0x4d);
    private static final Color RULE_LIGHT = new Color(0xcf, 0xcf, 0xcf);
    private static final Color RULE_DARK = new Color(0x3a, 0x3a, 0x3a);
    private static final Color NET_BG = new Color(0xf3, 0xf3, 0xf3);

    private static final Font TITLE = new Font(Font.HELVETICA, 18, Font.BOLD, INK);
    private static final Font TITLE_PERIOD = new Font(Font.HELVETICA, 18, Font.NORMAL, PERIOD_GREY);
    private static final Font COMPANY = new Font(Font.HELVETICA, 9f, Font.NORMAL, INK);
    private static final Font ADDRESS = new Font(Font.HELVETICA, 8.5f, Font.NORMAL, INK);
    private static final Font EMPLOYEE = new Font(Font.HELVETICA, 10.5f, Font.BOLD, INK);
    private static final Font LABEL = new Font(Font.HELVETICA, 8.5f, Font.NORMAL, MUTED);
    private static final Font VALUE = new Font(Font.HELVETICA, 10f, Font.NORMAL, INK);
    private static final Font SECTION = new Font(Font.HELVETICA, 10f, Font.NORMAL, INK);
    private static final Font HEAD = new Font(Font.HELVETICA, 10f, Font.BOLD, INK);
    private static final Font BODY = new Font(Font.HELVETICA, 10f, Font.NORMAL, INK);
    private static final Font BOLD = new Font(Font.HELVETICA, 10f, Font.BOLD, INK);
    private static final Font NET_LABEL = new Font(Font.HELVETICA, 10f, Font.NORMAL, INK);
    private static final Font NET_VALUE = new Font(Font.HELVETICA, 10f, Font.BOLD, INK);
    private static final Font NOTE_BOLD = new Font(Font.HELVETICA, 9.5f, Font.BOLD, INK);
    private static final Font NOTE = new Font(Font.HELVETICA, 9.5f, Font.ITALIC, INK);
    private static final Font FOOTER_STAR = new Font(Font.HELVETICA, 11f, Font.NORMAL, INK);
    private static final Font FOOTER = new Font(Font.HELVETICA, 7.5f, Font.ITALIC, INK);

    /** Deduction lines that are the employee's own statutory contributions (template section B). */
    private static final Pattern EMPLOYEE_CONTRIBUTION = Pattern.compile(
            "(?i)^\\s*(e?pf|esi|esic|vpf)\\s*$|provident fund|\\b(e?pf|esi|esic|vpf)\\b.*\\bemployee\\b|\\bemployee\\b.*\\b(e?pf|esi|esic|vpf)\\b|employee'?s? state insurance");

    /** One component row on the earnings, deductions or contributions table. {@code ytd} is null
     * unless the "Include YTD" setting is on; the 2-arg constructor keeps every existing caller
     * that never heard of YTD unchanged. */
    public record Line(String name, BigDecimal amount, BigDecimal ytd) {
        public Line(String name, BigDecimal amount) {
            this(name, amount, null);
        }
    }

    /** One row of the optional Leave Summary addendum — a real leave balance as of the run's
     * cycle end, not a payslip-specific concept. */
    public record LeaveLine(String leaveType, BigDecimal balance) {}

    /** One row of the optional Arrears Breakup addendum — one real {@code Arrears} record applied
     * to this run, broken out under the single consolidated "Arrears"/"Arrears Recovery" line item
     * it was folded into. */
    public record ArrearLine(String reason, LocalDate periodStart, LocalDate periodEnd, BigDecimal amount) {}

    /** Everything the payslip "Body/Header Customisation" screen (§3.9) controls, bundled so adding
     * one of these settings doesn't mean threading a new positional field through every existing
     * {@link PayslipPdfModel} call site. {@code contributions} are EMPLOYER contributions. */
    public record PayslipExtras(boolean excludeNaFields, String earningsHeading, String deductionsHeading,
                                 List<String> identityFields, String uanNumber, String esiNumber, String panNumber,
                                 String paymentMode,
                                 String logoAlignment, int logoSize, String logoShape,
                                 List<LeaveLine> leaveSummary, List<ArrearLine> arrearBreakup,
                                 boolean includeYtd, List<Line> contributions) {
        public static PayslipExtras none() {
            return new PayslipExtras(false, null, null, PayslipFields.DEFAULT_KEYS, null, null, null, null,
                    "RIGHT", 70, "SQUARE", List.of(), List.of(), true, List.of());
        }
    }

    // documentHeaderText overrides the "PAYSLIP" title word, footerText the footer line; logo and
    // companyAddress are optional and simply omitted when absent.
    public record PayslipPdfModel(String companyName, String currency, String periodLabel,
                                  LocalDate cycleStart, LocalDate cycleEnd,
                                  String employeeName, String employeeCode, String department,
                                  String designation, LocalDate joiningDate,
                                  int cycleDays, int employedDays, BigDecimal lopDays,
                                  List<Line> earnings, List<Line> deductions,
                                  BigDecimal grossPay, BigDecimal totalDeductions, BigDecimal netPay,
                                  String documentHeaderText, String footerText, byte[] logo,
                                  PayslipExtras extras, String companyAddress) {}

    private static final String DEFAULT_TITLE = "PAYSLIP";
    private static final String DEFAULT_FOOTER = "This is computer generated statement, does not require signature.";

    public byte[] render(PayslipPdfModel m) {
        return render(m, null);
    }

    /** {@code password}, when non-blank, encrypts the PDF so it can't be opened without it — the
     * "Enable password protection for payslips" setting (§3.9), resolved by the caller. */
    public byte[] render(PayslipPdfModel m, String password) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 24, 26, 30, 30);
        try {
            PdfWriter writer = PdfWriter.getInstance(doc, out);
            if (password != null && !password.isBlank()) {
                writer.setEncryption(password.getBytes(), password.getBytes(),
                        PdfWriter.ALLOW_PRINTING, PdfWriter.STANDARD_ENCRYPTION_128);
            }
            doc.open();
            PayslipExtras extras = m.extras() != null ? m.extras() : PayslipExtras.none();

            doc.add(header(writer, m, extras));

            Paragraph name = new Paragraph(upper(orDash(m.employeeName())), EMPLOYEE);
            name.setSpacingBefore(10);
            doc.add(name);
            doc.add(rule(1.1f, RULE_DARK, 5, 2));

            doc.add(identityGrid(m, extras));
            doc.add(rule(0.6f, RULE_LIGHT, 20, 6));

            doc.add(sectionHeading("SALARY DETAILS"));
            doc.add(rule(0.6f, RULE_LIGHT, 5, 0));
            doc.add(daysGrid(m));
            doc.add(rule(0.6f, RULE_LIGHT, 16, 2));

            doc.add(componentsSection(m, extras));

            doc.add(netBox(m));

            if (!extras.arrearBreakup().isEmpty()) {
                doc.add(arrearBreakupTable(extras));
            }

            Paragraph note = new Paragraph();
            note.add(new Chunk("**Note :", NOTE_BOLD));
            note.add(new Chunk("    All amounts displayed in this payslip are in " + orDash(m.currency()), NOTE));
            note.setSpacingBefore(8);
            doc.add(note);

            String footerText = m.footerText() != null && !m.footerText().isBlank() ? m.footerText() : DEFAULT_FOOTER;
            Paragraph footer = new Paragraph();
            footer.add(new Chunk("* ", FOOTER_STAR));
            footer.add(new Chunk(footerText, FOOTER));
            footer.setSpacingBefore(24);
            doc.add(footer);
        } catch (DocumentException e) {
            throw new IllegalStateException("Failed to render payslip PDF", e);
        } finally {
            if (doc.isOpen()) {
                doc.close();
            }
        }
        return out.toByteArray();
    }

    // ---------------------------------------------------------------- header

    /** Title + company block on one side, logo (if any) on the other — side chosen by the
     * "Company Logo Alignment" setting. A logo that fails to decode is dropped, never fatal. */
    private PdfPTable header(PdfWriter writer, PayslipPdfModel m, PayslipExtras extras) {
        Paragraph block = new Paragraph();
        block.setLeading(0, 1.15f);
        String titleWord = m.documentHeaderText() != null && !m.documentHeaderText().isBlank()
                ? m.documentHeaderText().trim() : DEFAULT_TITLE;
        block.add(new Chunk(titleWord, TITLE));
        block.add(new Chunk(" " + shortPeriod(m.periodLabel()), TITLE_PERIOD));

        PdfPCell textCell = borderless();
        textCell.addElement(block);
        Paragraph company = new Paragraph(upper(orDash(m.companyName())), COMPANY);
        company.setSpacingBefore(8);
        textCell.addElement(company);
        if (m.companyAddress() != null && !m.companyAddress().isBlank()) {
            Paragraph address = new Paragraph(upper(m.companyAddress().trim()), ADDRESS);
            address.setLeading(0, 1.4f);
            address.setSpacingBefore(8);
            textCell.addElement(address);
        }

        PdfPCell logoCell = null;
        if (m.logo() != null && m.logo().length > 0) {
            try {
                float size = extras.logoSize() > 0 ? extras.logoSize() : 70;
                Image raw = Image.getInstance(m.logo());
                // Template: circular logo, top right — regardless of the older alignment/shape settings.
                Image image = circularCrop(writer, raw, size);
                logoCell = new PdfPCell(image, false);
                logoCell.setBorder(Rectangle.NO_BORDER);
                logoCell.setPadding(0);
                logoCell.setVerticalAlignment(Element.ALIGN_TOP);
            } catch (Exception ignored) {
                logoCell = null; // corrupt or unsupported image bytes — render without a logo
            }
        }

        PdfPTable t;
        if (logoCell == null) {
            t = new PdfPTable(1);
            t.addCell(textCell);
        } else {
            logoCell.setHorizontalAlignment(Element.ALIGN_RIGHT);
            t = new PdfPTable(new float[] {3f, 1.3f});
            t.addCell(textCell);
            t.addCell(logoCell);
        }
        t.setWidthPercentage(100);
        return t;
    }

    // ---------------------------------------------------------------- identity + days grids

    /** Template order, always: Employee Number, Date Joined, Department, Designation, then
     * Payment Mode, UAN, PAN Number. No ESI Number and no leave summary: the template has neither.
     * A field with no value on file keeps its label with a blank value, so the layout never shifts. */
    private static final List<String> TEMPLATE_FIELDS = List.of(
            "dateOfJoining", "department", "designation", "paymentMode", "uan", "pan");

    private PdfPTable identityGrid(PayslipPdfModel m, PayslipExtras extras) {
        List<String> keys = TEMPLATE_FIELDS;

        List<String[]> pairs = new ArrayList<>();
        pairs.add(new String[] {"Employee Number", blankIfNull(m.employeeCode())});
        for (String key : keys) {
            String value = switch (key) {
                case "dateOfJoining" -> m.joiningDate() == null ? null : DATE.format(m.joiningDate());
                case "department" -> m.department();
                case "designation" -> m.designation();
                case "uan" -> extras.uanNumber();
                case "esi" -> extras.esiNumber();
                case "pan" -> extras.panNumber();
                case "paymentMode" -> extras.paymentMode();
                default -> null;
            };
            pairs.add(new String[] {PayslipFields.LABEL.getOrDefault(key, key), blankIfNull(value)});
        }
        return labelValueGrid(pairs);
    }

    private PdfPTable daysGrid(PayslipPdfModel m) {
        BigDecimal lop = m.lopDays() == null ? BigDecimal.ZERO : m.lopDays();
        BigDecimal payable = BigDecimal.valueOf(m.employedDays()).subtract(lop).max(BigDecimal.ZERO);
        List<String[]> pairs = List.of(
                new String[] {"Actual Payable Days", fixed(BigDecimal.valueOf(m.employedDays()), 1)},
                new String[] {"Total Working Days", fixed(BigDecimal.valueOf(m.cycleDays()), 1)},
                new String[] {"Loss Of Pay Days", fixed(lop, 2)},
                new String[] {"Days Payable", plain(payable)});
        return labelValueGrid(pairs);
    }

    private PdfPTable labelValueGrid(List<String[]> pairs) {
        PdfPTable t = new PdfPTable(4);
        t.setWidthPercentage(100);
        for (int start = 0; start < pairs.size(); start += 4) {
            for (int i = start; i < start + 4; i++) {
                PdfPCell c = borderless(i < pairs.size() ? pairs.get(i)[0] : "", LABEL);
                c.setPaddingTop(start == 0 ? 8 : 15);
                c.setPaddingBottom(1);
                t.addCell(c);
            }
            for (int i = start; i < start + 4; i++) {
                PdfPCell c = borderless(i < pairs.size() && pairs.get(i)[1] != null ? pairs.get(i)[1] : "", VALUE);
                c.setPaddingBottom(1);
                t.addCell(c);
            }
        }
        return t;
    }

    // ---------------------------------------------------------------- earnings / contributions / deductions

    private PdfPTable componentsSection(PayslipPdfModel m, PayslipExtras extras) {
        boolean ytd = extras.includeYtd();
        String earningsHeading = blankOr(extras.earningsHeading(), "Earnings");
        String deductionsHeading = blankOr(extras.deductionsHeading(), "Taxes & Deductions");

        List<Line> contributionsB = new ArrayList<>();
        List<Line> deductionsC = new ArrayList<>();
        for (Line l : m.deductions()) {
            if (l.name() != null && !l.name().toLowerCase(Locale.ENGLISH).contains("employer")
                    && EMPLOYEE_CONTRIBUTION.matcher(l.name()).find()) {
                contributionsB.add(new Line(contributionLabel(l.name()), l.amount(), l.ytd()));
            } else {
                deductionsC.add(l);
            }
        }
        BigDecimal totalB = sum(contributionsB);
        BigDecimal totalDeductions = m.totalDeductions() == null ? sum(m.deductions()) : m.totalDeductions();
        BigDecimal totalC = totalDeductions.subtract(totalB);

        PdfPTable left = halfTable(ytd);
        List<Line> earnings = templateEarnings(m.earnings());
        section(left, upper(earningsHeading), earnings, "Total " + earningsHeading + " (A)",
                m.grossPay(), sumYtd(earnings), ytd, false);

        PdfPTable right = halfTable(ytd);
        section(right, "CONTRIBUTIONS", contributionsB, "Total Contributions (B)", totalB, sumYtd(contributionsB), ytd, false);
        section(right, upper(deductionsHeading), deductionsC, "Total " + deductionsHeading + " (C)",
                totalC, sumYtd(deductionsC), ytd, true);
        if (!extras.contributions().isEmpty()) {
            section(right, "EMPLOYER CONTRIBUTIONS", extras.contributions(), "Total Employer Contributions",
                    sum(extras.contributions()), sumYtd(extras.contributions()), ytd, true);
        }

        PdfPTable outer = new PdfPTable(2);
        outer.setWidthPercentage(100);
        outer.setSplitLate(false);
        PdfPCell lc = new PdfPCell();
        lc.setBorder(Rectangle.RIGHT);
        lc.setBorderColorRight(RULE_LIGHT);
        lc.setBorderWidthRight(0.6f);
        lc.setPadding(0);
        lc.setPaddingRight(8);
        lc.addElement(left);
        PdfPCell rc = new PdfPCell();
        rc.setBorder(Rectangle.NO_BORDER);
        rc.setPadding(0);
        rc.setPaddingLeft(8);
        rc.addElement(right);
        outer.addCell(lc);
        outer.addCell(rc);
        return outer;
    }

    /**
     * Earnings in the payslip template's sequence — Basic, HRA, LTA, Other/Special Allowance,
     * Conveyance, then anything else (bonus, arrears, ...), with Food Allowance always last —
     * whatever the catalog's Order of Components says. Short names get the template's full form:
     * "HRA" prints as "HRA (House Rent Allowance)", "LTA" as "LTA (Travel Reimbursement)".
     * Used for both the PDF and the on-screen payslip so the two never disagree.
     */
    public static List<Line> templateEarnings(List<Line> earnings) {
        if (earnings == null) return List.of();
        List<Line> out = new ArrayList<>();
        for (Line l : earnings) out.add(new Line(fullEarningName(l.name()), l.amount(), l.ytd()));
        out.sort(java.util.Comparator.comparingInt(l -> earningRank(l.name()))); // stable: ties keep catalog order
        return out;
    }

    private static String fullEarningName(String name) {
        if (name == null) return null;
        String n = name.trim();
        if (n.equalsIgnoreCase("HRA")) return "HRA (House Rent Allowance)";
        if (n.equalsIgnoreCase("LTA")) return "LTA (Travel Reimbursement)";
        return name;
    }

    private static int earningRank(String name) {
        String n = name == null ? "" : name.trim().toLowerCase(Locale.ENGLISH);
        if (n.equals("basic")) return 0;
        if (n.startsWith("hra") || n.contains("house rent")) return 1;
        if (n.startsWith("lta") || n.contains("leave travel") || n.contains("travel reimbursement")) return 2;
        if (n.contains("other") || n.contains("special")) return 3;
        if (n.contains("conveyance")) return 4;
        if (n.contains("food")) return 6;
        return 5;
    }

    private PdfPTable halfTable(boolean ytd) {
        PdfPTable t = new PdfPTable(ytd ? new float[] {1.9f, 1f, 1.05f} : new float[] {3f, 1.2f});
        t.setWidthPercentage(100);
        t.setSplitLate(false);
        return t;
    }

    private void section(PdfPTable t, String heading, List<Line> lines, String totalLabel, BigDecimal total,
                         BigDecimal totalYtd, boolean ytd, boolean gapBefore) {
        float top = gapBefore ? 12 : 3;
        t.addCell(amountCell(heading, HEAD, Element.ALIGN_LEFT, top));
        t.addCell(amountCell("Amount", HEAD, Element.ALIGN_RIGHT, top));
        if (ytd) t.addCell(amountCell("YTD", HEAD, Element.ALIGN_RIGHT, top));
        for (Line l : lines) {
            t.addCell(amountCell(l.name(), BODY, Element.ALIGN_LEFT, 2));
            t.addCell(amountCell(money(l.amount()), BODY, Element.ALIGN_RIGHT, 2));
            if (ytd) t.addCell(amountCell(money(l.ytd()), BODY, Element.ALIGN_RIGHT, 2));
        }
        t.addCell(amountCell(totalLabel, BOLD, Element.ALIGN_LEFT, 2));
        t.addCell(amountCell(money(total), BODY, Element.ALIGN_RIGHT, 2));
        if (ytd) t.addCell(amountCell(money(totalYtd), BODY, Element.ALIGN_RIGHT, 2));
    }

    private PdfPCell amountCell(String text, Font font, int align, float paddingTop) {
        PdfPCell c = borderless(text == null ? "" : text, font);
        c.setHorizontalAlignment(align);
        c.setLeading(0, 1.2f);
        c.setPaddingTop(paddingTop);
        c.setPaddingBottom(1.5f);
        c.setPaddingLeft(align == Element.ALIGN_LEFT ? 0 : 2);
        c.setPaddingRight(align == Element.ALIGN_RIGHT ? 0 : 2);
        return c;
    }

    /** "PF" → "PF Employee" (and ESI/VPF likewise), matching the template's wording. */
    private static String contributionLabel(String name) {
        String n = name.trim();
        return n.matches("(?i)e?pf|esi|esic|vpf") ? n.toUpperCase(Locale.ENGLISH) + " Employee" : n;
    }

    // ---------------------------------------------------------------- net box + addenda

    private PdfPTable netBox(PayslipPdfModel m) {
        PdfPTable t = new PdfPTable(new float[] {1f, 1.25f});
        t.setWidthPercentage(100);
        t.setSpacingBefore(28);
        t.setSpacingAfter(4);
        t.addCell(netCell("Net Salary Payable ( A - B - C )", NET_LABEL, Element.ALIGN_LEFT, 10, 4));
        t.addCell(netCell(money(m.netPay()), NET_VALUE, Element.ALIGN_RIGHT, 10, 4));
        String words = AmountInWords.inWords(m.netPay()).replaceAll(" Only$", " only");
        t.addCell(netCell("Net Salary in words", NET_LABEL, Element.ALIGN_LEFT, 4, 11));
        t.addCell(netCell(words, NET_LABEL, Element.ALIGN_RIGHT, 4, 11));
        return t;
    }

    private PdfPCell netCell(String text, Font font, int align, float top, float bottom) {
        PdfPCell c = borderless(text, font);
        c.setBackgroundColor(NET_BG);
        c.setHorizontalAlignment(align);
        c.setVerticalAlignment(Element.ALIGN_TOP);
        c.setLeading(0, 1.2f);
        c.setPaddingTop(top);
        c.setPaddingBottom(bottom);
        c.setPaddingLeft(align == Element.ALIGN_LEFT ? 10 : 4);
        c.setPaddingRight(align == Element.ALIGN_RIGHT ? 4 : 4);
        return c;
    }

    private PdfPTable arrearBreakupTable(PayslipExtras extras) {
        PdfPTable t = new PdfPTable(new float[] {4f, 3f, 2f});
        t.setWidthPercentage(100);
        t.setSpacingBefore(10);
        t.addCell(amountCell("ARREARS BREAKUP", HEAD, Element.ALIGN_LEFT, 3));
        t.addCell(amountCell("Period", HEAD, Element.ALIGN_LEFT, 3));
        t.addCell(amountCell("Amount", HEAD, Element.ALIGN_RIGHT, 3));
        for (ArrearLine a : extras.arrearBreakup()) {
            t.addCell(amountCell(a.reason(), BODY, Element.ALIGN_LEFT, 2));
            t.addCell(amountCell(DATE.format(a.periodStart()) + " - " + DATE.format(a.periodEnd()), BODY, Element.ALIGN_LEFT, 2));
            t.addCell(amountCell(money(a.amount()), BODY, Element.ALIGN_RIGHT, 2));
        }
        return t;
    }

    // ---------------------------------------------------------------- primitives

    private Paragraph sectionHeading(String text) {
        return new Paragraph(text, SECTION);
    }

    private PdfPTable rule(float width, Color color, float before, float after) {
        PdfPTable t = new PdfPTable(1);
        t.setWidthPercentage(100);
        t.setSpacingBefore(before);
        t.setSpacingAfter(after);
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.BOTTOM);
        c.setBorderWidthBottom(width);
        c.setBorderColorBottom(color);
        c.setFixedHeight(0.5f);
        c.setPadding(0);
        t.addCell(c);
        return t;
    }

    private PdfPCell borderless() {
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.NO_BORDER);
        c.setPadding(0);
        return c;
    }

    private PdfPCell borderless(String text, Font font) {
        PdfPCell c = new PdfPCell(new Phrase(text, font));
        c.setBorder(Rectangle.NO_BORDER);
        c.setPadding(0);
        return c;
    }

    /** Fits {@code source} inside a circle inscribed in a {@code size}x{@code size} box, contain-fit,
     * on an isolated {@link PdfTemplate} so the clip never leaks into the page's content stream. */
    private Image circularCrop(PdfWriter writer, Image source, float size) throws DocumentException {
        PdfContentByte cb = writer.getDirectContent();
        PdfTemplate tp = cb.createTemplate(size, size);
        tp.saveState();
        tp.circle(size / 2f, size / 2f, size / 2f);
        tp.clip();
        tp.newPath();

        float scale = Math.min(size / source.getWidth(), size / source.getHeight());
        float w = source.getWidth() * scale;
        float h = source.getHeight() * scale;
        tp.addImage(source, w, 0, 0, h, (size - w) / 2f, (size - h) / 2f);
        tp.restoreState();

        return Image.getInstance(tp);
    }

    /** "October 2026" → "OCT 2026"; anything that isn't "Month yyyy" is just upper-cased. */
    static String shortPeriod(String periodLabel) {
        if (periodLabel == null) return "";
        try {
            return PERIOD_OUT.format(YearMonth.parse(periodLabel.trim(), PERIOD_IN)).toUpperCase(Locale.ENGLISH);
        } catch (DateTimeParseException e) {
            return periodLabel.toUpperCase(Locale.ENGLISH);
        }
    }

    private static BigDecimal sum(List<Line> lines) {
        BigDecimal total = BigDecimal.ZERO;
        for (Line l : lines) total = total.add(l.amount() == null ? BigDecimal.ZERO : l.amount());
        return total;
    }

    private static BigDecimal sumYtd(List<Line> lines) {
        BigDecimal total = BigDecimal.ZERO;
        for (Line l : lines) total = total.add(l.ytd() == null ? BigDecimal.ZERO : l.ytd());
        return total;
    }

    /** Two decimal places, half-up, thousands-grouped — locale-independent so output never varies by server locale. */
    static String money(BigDecimal amount) {
        DecimalFormat f = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ENGLISH));
        f.setRoundingMode(RoundingMode.HALF_UP);
        return f.format(amount == null ? BigDecimal.ZERO : amount);
    }

    private static String fixed(BigDecimal value, int scale) {
        return (value == null ? BigDecimal.ZERO : value).setScale(scale, RoundingMode.HALF_UP).toPlainString();
    }

    private static String plain(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).stripTrailingZeros().toPlainString();
    }

    private static String upper(String s) {
        return s == null ? null : s.toUpperCase(Locale.ENGLISH);
    }

    private static String blankOr(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s.trim();
    }

    private static String blankIfNull(String s) {
        return s == null || s.isBlank() ? "" : s;
    }

    private static String orDash(String s) {
        return s == null || s.isBlank() ? "-" : s;
    }
}
