package me.blueslime.meteor.color.renders;

import java.util.List;
import me.blueslime.meteor.color.UniversalColorParser;

@Deprecated
public interface Renderer<T> {
    T render(List<UniversalColorParser.Segment> segments);
}
