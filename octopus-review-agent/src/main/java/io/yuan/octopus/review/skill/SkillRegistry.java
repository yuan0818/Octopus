package io.yuan.octopus.review.skill;

import io.yuan.octopus.review.entity.AgentSkill;
import io.yuan.octopus.review.repository.AgentSkillRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Component
public class SkillRegistry {

    private static final Logger log = LoggerFactory.getLogger(SkillRegistry.class);

    private static final com.google.gson.Gson GSON = new com.google.gson.Gson();
    private final AgentSkillRepository repository;
    private final Map<String, Skill> cache = new java.util.concurrent.ConcurrentHashMap<>();

    public SkillRegistry(AgentSkillRepository repository) {
        this.repository = repository;
    }

    /** All review skills, including disabled ones, in a stable order. */
    public List<Skill> getAllSkills() {
        return cache.values().stream().sorted(java.util.Comparator.comparing(Skill::getId)).toList();
    }

    @PostConstruct
    public void init() {
        List<AgentSkill> all = repository.findAll();
        for (AgentSkill s : all) {
            cache.put(s.getId(), toSkill(s));
        }
        if (cache.isEmpty()) {
            log.warn("No skills found in DB. Ensure data.sql has been executed.");
        }
        log.info("SkillRegistry initialized: {} skills from DB", cache.size());
    }

    /**
     * Saves a review skill. Workspace tasks are defined in code (BuiltinCapabilities) and are not stored here.
     * The cache is updated after commit, so a rolled-back save never becomes visible.
     */
    @Transactional
    public void register(Skill skill) {
        if(skill.getId()==null || !skill.getId().matches("[A-Za-z0-9_.-]{1,100}") || skill.getName()==null || skill.getName().isBlank())throw new IllegalArgumentException("技能 ID 或名称无效");
        if(skill.getName().length()>200 || (skill.getDescription()!=null && skill.getDescription().length()>2000))throw new IllegalArgumentException("技能名称或说明过长");
        AgentSkill entity = repository.findById(skill.getId()).orElseGet(AgentSkill::new);
        entity.setId(skill.getId());
        entity.setName(skill.getName());
        entity.setDescription(skill.getDescription());
        entity.setPromptTemplateId(skill.getPromptTemplateId());
        entity.setPreferredProvider(skill.getPreferredProvider());
        entity.setOutputParser(skill.getOutputParser());
        entity.setMaxTokens(skill.getMaxTokens());
        entity.setEnabled(skill.isEnabled());
        entity.setInstructions(skill.getInstructions());
        entity.setReferencesJson(GSON.toJson(skill.getReferences()));
        repository.save(entity);
        Skill saved=toSkill(entity);
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                @Override public void afterCommit() {cache.put(saved.getId(),saved);}
            });
        } else cache.put(saved.getId(), saved);
        log.debug("Registered skill: {} ({})", skill.getId(), skill.getName());
    }

    public Skill get(String id) {
        Skill skill = cache.get(id);
        if (skill == null) {
            throw new IllegalArgumentException("Skill not found: " + id
                    + ". Available: " + String.join(", ", cache.keySet()));
        }
        return skill;
    }

    public List<Skill> getEnabledSkills() {
        return cache.values().stream().filter(Skill::isEnabled).collect(Collectors.toList());
    }

    public Skill resolve(String skillId) {
        if(skillId!=null && cache.containsKey(skillId)) {
            Skill selected=cache.get(skillId);
            if(!selected.isEnabled())throw new IllegalArgumentException("技能已停用");
            return selected;
        }
        Skill fallback=cache.get("code-review");
        if(fallback!=null && fallback.isEnabled())return fallback;
        return getAllSkills().stream().filter(Skill::isEnabled).findFirst().orElse(null);
    }

    @Transactional
    public void remove(String id) {
        cache.remove(id);
        repository.deleteById(id);
        log.debug("Removed skill: {}", id);
    }

    @Transactional
    public void toggle(String id) {
        Skill current=get(id);
        register(new Skill(id,current.getName(),current.getDescription(),current.getPromptTemplateId(),current.getPreferredProvider(),current.getOutputParser(),current.getMaxTokens(),!current.isEnabled(),current.getInstructions(),current.getReferences()));
    }

    private Skill toSkill(AgentSkill entity) {
        return new Skill(entity.getId(), entity.getName(), entity.getDescription(),
                entity.getPromptTemplateId(), entity.getPreferredProvider(),
                entity.getOutputParser(), entity.getMaxTokens(), entity.isEnabled(), entity.getInstructions(),
                entity.getReferencesJson() == null || entity.getReferencesJson().isBlank() ? List.of()
                        : GSON.fromJson(entity.getReferencesJson(), new com.google.gson.reflect.TypeToken<List<SkillPackage.SkillReference>>() {}.getType()));
    }
}
