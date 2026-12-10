package org.smalltech.hashtaglocal_backend.entity;

import com.vladmihalcea.hibernate.type.json.JsonType;
import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Type;
import org.hibernate.annotations.UpdateTimestamp;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectReason;
import org.smalltech.hashtaglocal_backend.model.enums.QuizRejectSubReason;
import org.smalltech.hashtaglocal_backend.model.enums.QuizStatus;

/**
 * Daily quiz content for a locality, entered by ops through the admin portal (AI generation comes
 * later). The quiz↔date binding lives on {@code bulletins} ({@code quiz_id} + {@code date}); this
 * table holds only the content. Options are JSONB maps ({@code {"text": ...}}) so richer option
 * payloads (images, hints) need no schema change.
 */
@Entity
@Table(name = "quizzes")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuizEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "locality_id", nullable = false)
  private Locality locality;

  @Column(nullable = false, columnDefinition = "text")
  private String question;

  @Type(JsonType.class)
  @Column(name = "option_1", columnDefinition = "jsonb", nullable = false)
  private Map<String, Object> option1;

  @Type(JsonType.class)
  @Column(name = "option_2", columnDefinition = "jsonb", nullable = false)
  private Map<String, Object> option2;

  @Type(JsonType.class)
  @Column(name = "option_3", columnDefinition = "jsonb", nullable = false)
  private Map<String, Object> option3;

  @Type(JsonType.class)
  @Column(name = "option_4", columnDefinition = "jsonb", nullable = false)
  private Map<String, Object> option4;

  /** 1-based index of the correct option (1..4). */
  @Column(name = "answer_option_index", nullable = false)
  private Integer answerOptionIndex;

  /** Engaging explanation shown after an attempt — AI-generated at creation, ops-editable. */
  @Column(columnDefinition = "text")
  private String explanation;

  /**
   * Which AI wrote the quiz, as provider/model (e.g. "claude/claude-sonnet-5-5"), so admins can
   * compare quality. Null for hand-entered quizzes.
   */
  @Column(name = "generated_by_model", length = 100)
  private String generatedByModel;

  /**
   * Review lifecycle. The column default backfills existing hand-entered quizzes as PUBLISHED,
   * because ddl-auto=update cannot add a NOT NULL column to a populated table without one.
   */
  @Enumerated(EnumType.STRING)
  @Column(
      nullable = false,
      length = 20,
      columnDefinition = "varchar(20) not null default 'PUBLISHED'")
  @Builder.Default
  private QuizStatus status = QuizStatus.PUBLISHED;

  /** Why an admin rejected the quiz; set only when {@code status} is REJECTED. */
  @Enumerated(EnumType.STRING)
  @Column(name = "rejection_reason", columnDefinition = "varchar(30)")
  private QuizRejectReason rejectionReason;

  /** The detail behind the reason, chosen by the admin; always one of the reason's own. */
  @Enumerated(EnumType.STRING)
  @Column(name = "rejection_sub_reason", columnDefinition = "varchar(40)")
  private QuizRejectSubReason rejectionSubReason;

  /** Free-text note about the rejection; an admin must give one when the reason is OTHER. */
  @Column(name = "rejection_note", columnDefinition = "text")
  private String rejectionNote;

  /** The admin user who approved or rejected the quiz; null while pending, or for the evaluator. */
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "reviewed_by", foreignKey = @ForeignKey(name = "fk_quizzes_reviewed_by"))
  private UserEntity reviewedBy;

  /** When the admin approved or rejected the quiz. */
  @Column(name = "reviewed_at")
  private LocalDateTime reviewedAt;

  /**
   * The prompt version that wrote the quiz; null for hand-entered ones and for the built-in
   * fallback prompt. All versions of a prompt share its {@code key}.
   */
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "quiz_prompt_id", foreignKey = @ForeignKey(name = "fk_quizzes_quiz_prompt"))
  private QuizPromptEntity quizPrompt;

  @CreationTimestamp
  @Column(nullable = false, updatable = false)
  private LocalDateTime createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false, columnDefinition = "timestamp default now()")
  private LocalDateTime updatedAt;

  /** The key of the prompt that wrote the quiz, the same across its versions; null if none did. */
  public String getQuizPromptKey() {
    return quizPrompt == null ? null : quizPrompt.getKey();
  }
}
