package org.smalltech.hashtaglocal_backend.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.UpdateTimestamp;
import org.smalltech.hashtaglocal_backend.model.enums.QuizPromptType;

/**
 * One version of a quiz prompt. Rows that share a {@code key} are versions of the same prompt;
 * editing the text adds a row with the next {@code version} and switches the old one off, so each
 * quiz ({@code quizzes.quiz_prompt_id}) keeps pointing at the exact text that wrote it.
 */
@Entity
// Only changed columns are written, so an admin's save cannot overwrite the counters and turn flag
// that generation updates at the same time.
@DynamicUpdate
@Table(
    name = "quiz_prompts",
    uniqueConstraints =
        @UniqueConstraint(
            name = "quiz_prompts_key_version_key",
            columnNames = {"key", "version"}))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuizPromptEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  /**
   * Stays the same across the versions of one prompt, e.g. "A" or "evaluation". At most one version
   * of a key is active: the unique index {@code uq_quiz_prompts_active_key} on {@code key} where
   * {@code is_active} (migration V7). It is partial on purpose: a plain unique on {@code (key,
   * is_active)} would also allow only one inactive version, so a prompt could be edited once.
   */
  @Column(name = "key", nullable = false, length = 30)
  private String key;

  @Column(nullable = false)
  private Integer version;

  @Column(nullable = false, length = 40)
  private String name;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private QuizPromptType type;

  @Column(name = "prompt_text", nullable = false, columnDefinition = "text")
  private String promptText;

  /**
   * The topics a prompt with {topicBank} picks from, as one comma-separated list, e.g. "History,
   * Food". Empty for prompts that do not use it. Editing the list does not add a version; editing
   * the text does.
   */
  @Column(columnDefinition = "text")
  private String topics;

  /** For generators: in the rotation. For the evaluator: the version in use. */
  @Column(name = "is_active", nullable = false)
  @Builder.Default
  private boolean active = true;

  /**
   * Whether this generator has had its turn in the current cycle. Every prompt in the rotation is
   * picked once, in random order, before any is picked again.
   */
  @Column(name = "used_in_cycle", nullable = false, columnDefinition = "boolean default false")
  @Builder.Default
  private boolean usedInCycle = false;

  /** Replies to this version that could not be read as a quiz. They count as LLM rejections. */
  @Column(name = "unreadable_replies", nullable = false, columnDefinition = "integer default 0")
  @Builder.Default
  private int unreadableReplies = 0;

  /** Unreadable replies since the last readable one; too many takes it out of the rotation. */
  @Column(name = "unreadable_in_a_row", nullable = false, columnDefinition = "integer default 0")
  @Builder.Default
  private int unreadableInARow = 0;

  /** Taken out of the rotation automatically because its replies could not be read. */
  @Column(name = "auto_removed", nullable = false, columnDefinition = "boolean default false")
  @Builder.Default
  private boolean autoRemoved = false;

  /**
   * When an admin deleted the prompt; set on every version. A deleted prompt is out of the rotation
   * and hidden from the dashboard, but its rows stay so its quizzes keep their prompt.
   */
  @Column(name = "deleted_at")
  private LocalDateTime deletedAt;

  /** The admin who saved this version. */
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "created_by", foreignKey = @ForeignKey(name = "fk_quiz_prompts_created_by"))
  private UserEntity createdBy;

  @CreationTimestamp
  @Column(
      name = "created_at",
      nullable = false,
      updatable = false,
      columnDefinition = "timestamp default now()")
  private LocalDateTime createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false, columnDefinition = "timestamp default now()")
  private LocalDateTime updatedAt;
}
