package com.paranoia.distributed;

import com.paranoia.engine.model.FragilidadePoint;
import java.nio.file.Path;
import java.util.List;

@FunctionalInterface
interface SourceAnalysis {
    List<FragilidadePoint> analyze(Path path) throws Exception;
}
