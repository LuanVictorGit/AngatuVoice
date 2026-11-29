package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Profile;
import br.com.angatusistemas.voicerelay.entities.Report;
import br.com.angatusistemas.voicerelay.entities.StoredMessage;
import br.com.angatusistemas.voicerelay.utils.Fields;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.SlidingWindow;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;

/**
 * Complaints about people and messages. A person reports only what they can read, and the report keeps a copy of it, so
 * the administrators who look at it later see what was said even if it was edited or deleted meanwhile.
 *
 * @author Angatu Sistemas
 */
public final class ReportService {

    private static final int MIN_REASON = 3;
    private static final int MAX_REASON = 500;
    private static final int MAX_OPEN = 2000;
    private static final int KEPT = 5000;
    private static final int PAGE = 50;
    private static final long WINDOW_MS = 600_000;
    private static final SlidingWindow BY_PERSON = new SlidingWindow(5, WINDOW_MS);
    // Identities cost nothing, so the address they come from is bounded as well.
    private static final SlidingWindow BY_ADDRESS = new SlidingWindow(20, WINDOW_MS);
    private static final String TABLE = Saveable.tableName(Report.class);
    private static final String STATUS = "json_extract(data,'$.status')";
    private static final String AT = "json_extract(data,'$.at')";

    private ReportService() {
    }

    public static void start() {
        Saveable.createIndex(Report.class, "status");
        Saveable.createIndex(Report.class, "at");
        Saveable.createIndex(Report.class, "reporter");
    }

    static void sweep() {
        BY_PERSON.sweep();
        BY_ADDRESS.sweep();
    }

    static long openCount() {
        return Saveable.query(Count.class, "SELECT json_object('n',COUNT(*)) AS data FROM " + TABLE + " WHERE " + STATUS + "=?",
                Report.OPEN).getFirst().n();
    }

    static JsonObject handle(Session session, String type, JsonObject frame) {
        if (!"report.create".equals(type)) {
            throw new Refusal("Este pedido não existe.");
        }
        String reason = TextRules.clean(Fields.text(frame, "reason"));
        if (reason.length() < MIN_REASON || reason.length() > MAX_REASON) {
            throw new Refusal("Explique o motivo com 3 a 500 caracteres.");
        }
        String messageId = Fields.text(frame, "message");
        String named = Fields.text(frame, "person");
        StoredMessage message = messageId.isEmpty() ? null : ChatService.readable(session, messageId);
        if (message != null && !named.isEmpty() && !named.equals(message.getSender())) {
            throw new Refusal("A pessoa indicada não é quem escreveu essa mensagem.");
        }
        String person = message != null ? message.getSender() : named;
        if (person.equals(session.id)) {
            throw new Refusal("Você não pode denunciar a si mesmo.");
        }
        Profile profile = Ids.matches(Ids.PERSON, person) ? Saveable.findById(Profile.class, person) : null;
        // Authors from before profiles existed can still be reported through their message.
        if (profile == null && message == null) {
            throw new Refusal("Escolha a mensagem ou a pessoa que você quer denunciar.");
        }
        String about = message == null ? null : message.getId();
        Report report = new Report();
        report.setReporter(session.id);
        report.setReporterName(session.name);
        report.setPerson(person);
        report.setPersonName(profile != null ? profile.getName() : message.getName());
        report.setReason(reason);
        report.setAt(System.currentTimeMillis());
        report.setStatus(Report.OPEN);
        if (message != null) {
            report.setMessage(message.getId());
            report.setChat(message.getChat());
            report.setText(message.getText() == null ? "" : message.getText());
            report.setMessageTs(message.getTs());
            report.setMessageSeq(message.getSeq());
            report.setAttachments(message.getAttachments().size());
        }
        Report filed = file(session, report, about);
        if (filed == report) {
            announce(report);
        }
        return created(filed);
    }

    /* Counted and stored with the write turn held, so complaints sent together cannot all pass the same limit. The same
       complaint still waiting is the same report, and that one is returned. */
    private static Report file(Session session, Report report, String about) {
        return Saveable.computeInTransaction(() -> {
            List<Report> already = Saveable.query(Report.class, "SELECT data FROM " + TABLE + " WHERE json_extract(data,'$.reporter')=? AND "
                    + STATUS + "=? AND json_extract(data,'$.person')=? AND json_extract(data,'$.message') IS ? LIMIT 1",
                    session.id, Report.OPEN, report.getPerson(), about);
            if (!already.isEmpty()) {
                return already.getFirst();
            }
            if (!BY_PERSON.fits(session.id) || !BY_ADDRESS.fits(session.address)) {
                throw new Refusal("Você fez denúncias demais em pouco tempo. Espere alguns minutos.");
            }
            if (openCount() >= MAX_OPEN) {
                throw new Refusal("Há denúncias demais esperando análise. Tente de novo mais tarde.");
            }
            BY_PERSON.record(session.id);
            BY_ADDRESS.record(session.address);
            report.save();
            // Past the ceiling the oldest reports already dealt with are forgotten; open ones never are.
            long excess = Saveable.count(Report.class) - KEPT;
            if (excess > 0) {
                Saveable.query(Report.class, "DELETE FROM " + TABLE + " WHERE id IN (SELECT id FROM " + TABLE + " WHERE " + STATUS
                        + "<>? ORDER BY " + AT + " LIMIT ?)", Report.OPEN, excess);
            }
            return report;
        });
    }

    private static JsonObject created(Report report) {
        JsonObject answer = new JsonObject();
        answer.addProperty("id", report.getId());
        return answer;
    }

    static JsonObject list(JsonObject frame) {
        String status = Fields.text(frame, "status");
        if (!status.isEmpty() && !Report.OPEN.equals(status) && !Report.RESOLVED.equals(status) && !Report.DISMISSED.equals(status)) {
            throw new Refusal("Situação de denúncia inválida.");
        }
        long offset = Math.max(0, Fields.number(frame, "offset", 0));
        List<Object> args = new ArrayList<>(3);
        if (!status.isEmpty()) {
            args.add(status);
        }
        args.add(PAGE + 1);
        args.add(offset);
        List<Report> rows = Saveable.query(Report.class, "SELECT data FROM " + TABLE
                + (status.isEmpty() ? "" : " WHERE " + STATUS + "=?") + " ORDER BY " + AT + " DESC LIMIT ? OFFSET ?", args.toArray());
        JsonArray reports = new JsonArray();
        rows.stream().limit(PAGE).forEach(report -> reports.add(view(report)));
        JsonObject answer = new JsonObject();
        answer.add("reports", reports);
        answer.addProperty("next", rows.size() > PAGE ? offset + PAGE : 0);
        return answer;
    }

    static JsonObject resolve(Session session, JsonObject frame) {
        String id = Fields.text(frame, "id");
        String status = Fields.text(frame, "status");
        if (!Report.RESOLVED.equals(status) && !Report.DISMISSED.equals(status)) {
            throw new Refusal("Marque a denúncia como resolvida ou descartada.");
        }
        String note = TextRules.clean(Fields.text(frame, "note"));
        if (note.length() > MAX_REASON) {
            throw new Refusal("A anotação pode ter até 500 caracteres.");
        }
        Report report = id.isEmpty() || id.length() > 64 ? null : Saveable.mutate(Report.class, id, stored -> {
            stored.setStatus(status);
            stored.setNote(note);
            stored.setResolvedBy(session.id);
            stored.setResolvedAt(System.currentTimeMillis());
        });
        if (report == null) {
            throw new Refusal("Denúncia não encontrada.");
        }
        AuditLog.record(session.id, "admin.report.resolve", report.getPerson(),
                Report.RESOLVED.equals(status) ? "Resolvida" : "Descartada", "");
        announce(report);
        JsonObject answer = new JsonObject();
        answer.add("report", view(report));
        return answer;
    }

    private static void announce(Report report) {
        JsonObject event = new JsonObject();
        event.addProperty("t", "admin.report");
        event.add("report", view(report));
        event.addProperty("openReports", openCount());
        AdminService.toActiveAdministrators(event.toString());
    }

    private static JsonObject view(Report report) {
        JsonObject view = new JsonObject();
        view.addProperty("id", report.getId());
        view.addProperty("at", report.getAt());
        view.addProperty("status", report.getStatus());
        view.addProperty("reason", report.getReason());
        view.addProperty("reporter", report.getReporter());
        view.addProperty("reporterName", report.getReporterName());
        view.addProperty("person", report.getPerson());
        view.addProperty("personName", report.getPersonName());
        if (report.getMessage() != null) {
            view.addProperty("message", report.getMessage());
            view.addProperty("chat", report.getChat());
            view.addProperty("text", report.getText());
            view.addProperty("messageTs", report.getMessageTs());
            // Where the message sits in the history, so the panel can jump to it; reports filed before this carry none.
            if (report.getMessageSeq() > 0) {
                view.addProperty("seq", report.getMessageSeq());
            }
            view.addProperty("attachments", report.getAttachments());
        }
        if (!Report.OPEN.equals(report.getStatus())) {
            view.addProperty("note", report.getNote() == null ? "" : report.getNote());
            view.addProperty("resolvedBy", report.getResolvedBy());
            view.addProperty("resolvedAt", report.getResolvedAt());
        }
        return view;
    }

    private record Count(long n) {
    }
}
