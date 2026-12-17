package dev.studyforge.project;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.studyforge.infrastructure.ObjectStore;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

class DownloadTest {
    @Test
    void cleanupRequiresDefiniteRollback() {
        var objects = mock(ObjectStore.class);
        var store = new MaterialStore(null, null, null, objects, null);
        TransactionSynchronizationManager.initSynchronization();
        try {
            store.discardOnRollback("pending");
            var callback = TransactionSynchronizationManager.getSynchronizations().getFirst();
            callback.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
            callback.afterCompletion(TransactionSynchronization.STATUS_UNKNOWN);
            verifyNoInteractions(objects);
            callback.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            verify(objects).remove("pending");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void blocksTruncationAndSameLengthCorruption() {
        byte[] body = {1, 2, 3};
        var file = new MaterialStore.FileRef(1, "demo", body.length, MaterialStore.hash(body));
        assertThat(file.verify(body)).containsExactly(body);
        assertThatThrownBy(() -> file.verify(new byte[] {1, 2}))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> file.verify(new byte[] {1, 2, 0}))
                .isInstanceOf(ResponseStatusException.class);
    }
}
