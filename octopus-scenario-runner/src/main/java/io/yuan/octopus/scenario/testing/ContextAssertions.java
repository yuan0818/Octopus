package io.yuan.octopus.scenario.testing;

import java.util.*;
import static io.yuan.octopus.scenario.testing.IrValidator.*;

/** An explicit reference, never a string interpolation into an oracle or runtime code. */
public final class ContextAssertions {
    public record Reference(String key,String type,String field) {}
    public static boolean supports(String kind) {return Set.of("JSON_EQUALS_CONTEXT","JSON_CONTAINS_CONTEXT").contains(kind);}
    public static Reference reference(Object expected) {
        var ref=TestingJson.read(expected,Reference.class);
        require(ref!=null && ref.key()!=null,"上下文断言必须引用已声明变量");identifier(ref.key(),"assertion context");
        require(ref.type()!=null && Set.of("string","integer","number","boolean","object","array").contains(ref.type()),"上下文断言变量类型无效");
        require(ref.field()==null || ref.field().matches("[A-Za-z_][A-Za-z0-9_]*"),"数组比较 field 只能是直接属性名");return ref;
    }
}
