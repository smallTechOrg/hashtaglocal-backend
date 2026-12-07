package org.smalltech.hashtaglocal_backend.entity;

import com.vladmihalcea.hibernate.type.json.JsonType;
import jakarta.persistence.*;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Type;
import org.smalltech.hashtaglocal_backend.model.QuizPromptType;

/**
 * One version of a quiz prompt. Rows that share a {@code key} are versions of the same prompt;
 * editing the text adds a row with the next {@code version} and switches the old one off, so each
 * quiz ({@code quizzes.quiz_prompt_id}) keeps pointing at the exact text that wrote it.
 */
@Entity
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

  /** Stays the same across the versions of one prompt, e.g. "A" or "evaluation". */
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
   * The topics a prompt with {topicBank} picks from. Empty for prompts that do not use it. Editing
   * the list does not add a version; editing the text does.
   */
  @Type(JsonType.class)
  @Column(columnDefinition = "jsonb")
  private List<String> topics;

  /** For generators: in the rotation. For the evaluator: the version in use. */
  @Column(name = "is_active", nullable = false)
  @Builder.Default
  private boolean active = true;

  @Column(name = "created_by")
  private Long createdBy;
}
