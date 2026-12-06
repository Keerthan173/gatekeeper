package in.keer.gatekeeper.analytics.repository;

import in.keer.gatekeeper.analytics.model.AccessEventDocument;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.Instant;
import java.util.List;

public interface AccessEventRepository extends MongoRepository<AccessEventDocument, String> {

    List<AccessEventDocument> findByOccurredAtBetween(Instant from, Instant to);

    List<AccessEventDocument> findByOrganizationIdAndOccurredAtBetween(Long organizationId,
                                                                       Instant from, Instant to);

    List<AccessEventDocument> findByOrderByOccurredAtDesc(Pageable pageable);

    List<AccessEventDocument> findByOrganizationIdOrderByOccurredAtDesc(Long organizationId,
                                                                        Pageable pageable);
}