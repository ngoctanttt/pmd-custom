package quality;

final class PmdWebhookTest {
    void find(String cif) {
        // Deliberately invalid for a webhook test. NullGuard should report this line.
        query.setParameter("cif", cif);
        query.setParameter("second", cif);
    }

    private static final Query query = new Query();

    private static final class Query {
        void setParameter(String name, Object value) {
        }
    }
}
