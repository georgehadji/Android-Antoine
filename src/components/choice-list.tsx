import React from 'react'
import {Box, Text} from 'ink'
import {type IndicatorProps, type ItemProps} from 'ink-select-input'
import type {DownloadChoice} from '../lib/ytdlp.js'
import {useTheme} from '../theme.js'

const MARKS: Partial<Record<string, string>> = {video: '▶ ', audio: '♪ '}

// a plugin's rows (captions…) share one mark
export const choiceLabel = (choice: DownloadChoice) => `${MARKS[choice.kind] ?? '≡ '}${choice.label}`

export function ChoiceIndicator({isSelected}: IndicatorProps) {
  const theme = useTheme()
  return (
    <Box marginRight={1}>
      <Text color={theme.primary}>{isSelected ? '❯' : ' '}</Text>
    </Box>
  )
}

export function ChoiceItem({isSelected, label}: ItemProps) {
  const theme = useTheme()
  return (
    <Text color={theme.primary} bold={isSelected}>
      {label}
    </Text>
  )
}
