import { space } from '@hishaab/tokens';
import { View } from 'react-native';
import { AppText } from '../../src/ui/AppText';
import { Card } from '../../src/ui/Card';

/** Placeholder until SPEC-M054 (review queue). */
export default function Review() {
  return (
    <View style={{ padding: space.l }}>
      <Card>
        <AppText variant="title">Review</AppText>
        <AppText tone="soft">Questions about your transactions will appear here.</AppText>
      </Card>
    </View>
  );
}
