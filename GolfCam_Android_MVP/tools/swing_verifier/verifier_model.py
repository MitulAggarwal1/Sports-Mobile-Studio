"""Lightweight shared-backbone candidate model and temporal aggregation heads."""

from __future__ import annotations

import torch
from torch import nn


class MobileNetV3SmallFeatures(nn.Module):
    def __init__(self, backbone: nn.Module) -> None:
        super().__init__()
        self.features = backbone.features
        self.avgpool = backbone.avgpool

    def forward(self, frames: torch.Tensor) -> torch.Tensor:
        features = self.features(frames)
        return torch.flatten(self.avgpool(features), 1)


def aggregate_candidate_features(features: torch.Tensor, mode: str) -> torch.Tensor:
    if features.ndim != 3:
        raise ValueError("candidate features must have shape [batch, frames, features]")
    mean = features.mean(dim=1)
    if mode == "mean":
        return mean
    if mode == "mean_max":
        return torch.cat((mean, features.max(dim=1).values), dim=1)
    raise ValueError(f"Unknown aggregation mode: {mode}")


class CandidateHead(nn.Module):
    def __init__(self, feature_dim: int, aggregation: str, hidden_dim: int = 128) -> None:
        super().__init__()
        self.aggregation = aggregation
        input_dim = feature_dim if aggregation == "mean" else feature_dim * 2
        self.classifier = nn.Sequential(
            nn.Linear(input_dim, hidden_dim),
            nn.ReLU(),
            nn.Dropout(0.2),
            nn.Linear(hidden_dim, 1),
        )

    def forward(self, candidate_features: torch.Tensor) -> torch.Tensor:
        aggregated = aggregate_candidate_features(candidate_features, self.aggregation)
        return self.classifier(aggregated).squeeze(-1)


class SwingVerifierModel(nn.Module):
    def __init__(self, backbone: nn.Module, head: CandidateHead) -> None:
        super().__init__()
        self.backbone = backbone
        self.head = head

    def forward(self, frames: torch.Tensor) -> torch.Tensor:
        batch, frame_count, channels, height, width = frames.shape
        features = self.backbone(frames.reshape(batch * frame_count, channels, height, width))
        return self.head(features.reshape(batch, frame_count, -1))

